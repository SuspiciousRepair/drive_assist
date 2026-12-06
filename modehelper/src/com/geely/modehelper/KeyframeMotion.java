package com.geely.modehelper;

import android.media.Image;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.util.Log;

import java.nio.ByteBuffer;

/** Parked motion detection from the dashcam's OWN recording.
 *
 * The first attempt opened a second EVS connection to the `dvr` camera next
 * to DashRecorder's, and a Park->Reverse shift then left the factory reverse
 * camera frozen on a stale frame (2026-09-15; see git history of the removed
 * ParkedMonitoringProbe). Nothing but DashRecorder may open that camera.
 *
 * So this takes nothing from the camera. DashRecorder hands it each KEY
 * frame it has just encoded (one a second); a hardware decoder turns it back
 * into a picture; its luma, shrunk to 480x200, goes through MotionGate and
 * MotionEventPolicy, both desktop-tested. A key frame decodes on its own, so
 * nothing else of the stream is needed. At most one frame is in flight: if
 * the decoder is still busy, the next key frame is dropped, never queued. */
final class KeyframeMotion implements AutoCloseable {
    static final String TAG = "ModeHelper";
    static final int WIDTH = 480, HEIGHT = 200;

    interface Listener {
        /** Motion began: an event is now open. */
        void onEventStarted(int changedPixels);
        /** Once per analysed frame while an event is open. */
        void onEventActive();
        /** The event closed after its quiet tail. */
        void onEventFinished();
    }

    /** Takes the light level of each analysed key frame (LightMeter). */
    interface LightSink { void onLight(int level); }

    private final MediaCodec decoder;
    private final Listener listener;
    /** False: only the light is read, no motion is looked for. */
    private final boolean motionOn;
    private final LightSink light;
    private final MotionGate gate = MotionGate.withDvrZones(WIDTH, HEIGHT, true);
    private final MotionEventPolicy events = new MotionEventPolicy();
    private final byte[] gray = new byte[WIDTH * HEIGHT];
    private final Object lock = new Object();
    private final Thread thread;
    private final MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
    private byte[] pending = new byte[1 << 20];
    private int pendingLen;
    private long pendingPtsUs;
    private boolean hasPending;
    private volatile boolean closed;
    private long analysed;
    private final MotionStall stall = new MotionStall();

    /** No key frame was analysed for a long run of them: see MotionStall. */
    boolean stalled() { return stall.stalled(); }

    /** `format` is the encoder's output format (it carries csd-0/csd-1). */
    KeyframeMotion(MediaFormat format, int width, int height, Listener listener) throws Exception {
        this(format, width, height, listener, null);
    }

    /** With a `light` sink, each analysed key frame also gives its light
     * level. With no `listener`, that is all it does. */
    KeyframeMotion(MediaFormat format, int width, int height, Listener listener, LightSink light)
            throws Exception {
        this.listener = listener;
        this.motionOn = listener != null;
        this.light = light;
        MediaFormat f = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height);
        f.setByteBuffer("csd-0", format.getByteBuffer("csd-0").duplicate());
        f.setByteBuffer("csd-1", format.getByteBuffer("csd-1").duplicate());
        f.setInteger(MediaFormat.KEY_COLOR_FORMAT,
            MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible);
        decoder = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
        decoder.configure(f, null, null, 0);
        decoder.start();
        thread = new Thread(this::run, "dashcam-motion");
        thread.start();
    }

    /** Called on the encoder thread with a key frame; copies it (the
     * encoder's buffer is released right after) unless one is in flight. */
    void offer(ByteBuffer buf, int offset, int size, long ptsUs) {
        stall.offered();
        synchronized (lock) {
            if (hasPending || closed) return;
            if (pending.length < size) pending = new byte[size * 2];
            ByteBuffer d = buf.duplicate();
            d.limit(offset + size);
            d.position(offset);
            d.get(pending, 0, size);
            pendingLen = size;
            pendingPtsUs = ptsUs;
            hasPending = true;
            lock.notifyAll();
        }
    }

    private void run() {
        while (!closed) {
            synchronized (lock) {
                while (!hasPending && !closed) {
                    try { lock.wait(); } catch (InterruptedException e) { return; }
                }
                if (closed) return;
            }
            try {
                long t0 = android.os.SystemClock.elapsedRealtime();
                long c0 = android.os.SystemClock.currentThreadTimeMillis();
                decodeOne();
                cost(android.os.SystemClock.elapsedRealtime() - t0,
                     android.os.SystemClock.currentThreadTimeMillis() - c0);
            } catch (Throwable t) {
                if (!closed) Log.w(TAG, "motion: decode: " + t);
            } finally {
                synchronized (lock) { hasPending = false; }
            }
        }
    }

    // What one key frame costs, in the log every COST_EVERY frames: the
    // wall time of the decode (most of it is the hardware decoder at work)
    // and the CPU time of this thread (the copy, the shrink, the sums).
    private static final int COST_EVERY = 60;
    private long costFrames, costWallMs, costCpuMs;

    private void cost(long wallMs, long cpuMs) {
        costWallMs += wallMs;
        costCpuMs += cpuMs;
        if (++costFrames < COST_EVERY) return;
        Log.i(TAG, (motionOn ? "motion" : "light") + ": " + costFrames + " key frames, mean "
            + costWallMs / costFrames + " ms each, " + costCpuMs / costFrames + " ms of CPU on this thread");
        costFrames = costWallMs = costCpuMs = 0;
    }

    private void decodeOne() {
        int in = decoder.dequeueInputBuffer(200_000);
        if (in < 0) return;
        ByteBuffer ib = decoder.getInputBuffer(in);
        ib.clear();
        ib.put(pending, 0, pendingLen);
        decoder.queueInputBuffer(in, 0, pendingLen, pendingPtsUs, 0);
        // A decoder may hold a frame until more input arrives; then this
        // analyses the previous key frame, a second late. That is fine.
        for (int tries = 0; tries < 5 && !closed; tries++) {
            int out = decoder.dequeueOutputBuffer(info, 100_000);
            if (out < 0) continue;
            try {
                Image image = decoder.getOutputImage(out);
                if (image == null) return;
                Image.Plane y = image.getPlanes()[0];
                android.graphics.Rect crop = image.getCropRect();
                MotionGate.shrink(y.getBuffer(), y.getRowStride(), y.getPixelStride(),
                           crop.left, crop.top, crop.width(), crop.height(), gray, WIDTH, HEIGHT);
                image.close();
            } finally {
                decoder.releaseOutputBuffer(out, false);
            }
            analyse();
            return;
        }
    }

    private void analyse() {
        stall.analysed();
        // Closed while this frame was in the decoder: its owner has moved
        // on, and a late "event started" would leave it recording an event
        // nobody is watching.
        if (closed) return;
        if (light != null) {
            try { light.onLight(LightMeter.level(gray)); }
            catch (Throwable t) { Log.w(TAG, "light: " + t); }
        }
        if (!motionOn) return;
        long now = android.os.SystemClock.elapsedRealtime();
        MotionGate.Result r = gate.accept(gray);
        // Proof the decode path works, then a sparse heartbeat: without it a
        // quiet street and a decoder that never delivers look the same.
        if (++analysed == 1 || analysed % 300 == 0)
            Log.i(TAG, "motion: analysed " + analysed + " frames, last change " + r.changedPixels + " px");
        MotionEventPolicy.Result e = events.update(now, r.active);
        if (e.started) {
            if (r.edgeView >= 0 && r.edgeChangedPixels > 0) {
                Log.i(TAG, "motion: car-edge activity on view " + r.edgeView
                        + " (" + r.edgeChangedPixels + " px)");
            }
            listener.onEventStarted(r.changedPixels);
        } else if (e.active) listener.onEventActive();
        if (e.finished) listener.onEventFinished();
    }

    @Override public void close() {
        synchronized (lock) {
            if (closed) return;
            closed = true;
            lock.notifyAll();
        }
        try { thread.join(1_000); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        try { decoder.stop(); } catch (Throwable ignored) { }
        try { decoder.release(); } catch (Throwable ignored) { }
    }
}
