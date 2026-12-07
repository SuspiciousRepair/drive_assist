package com.geely.drivemem.util;

import android.content.Context;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.util.Log;

import com.geely.drivemem.car.CarAccess;

import java.io.File;
import java.nio.ByteBuffer;
import java.util.List;

/** Lossless 5-second dashcam clip extractor for Car Diary incidents.
 *
 * DashRecorder writes keyframes every 1 second (IFRAME_SEC = 1), so seeking to
 * the previous sync frame around (target - 3 s) and remuxing until (target + 2 s)
 * produces a ~3-5 MB standalone MP4 in under half a second with zero re-encoding,
 * instead of locking a ~600 MB 5-minute segment in keep/. */
public final class DiaryClipTrimmer {
    private DiaryClipTrimmer() {}

    public static final String DIR_NAME = "diary_clips";
    public static final long PRE_MS = 3_000L;
    public static final long POST_MS = 2_000L;
    /** Fallback sample buffer when the track does not state its largest sample. */
    private static final int BUF_SIZE = 4 * 1024 * 1024;

    public static File dir(Context ctx) {
        File base = ctx.getExternalFilesDir(null);
        if (base == null) base = ctx.getFilesDir();
        File d = new File(base, DIR_NAME);
        FileOps.ensureDir(d);
        return d;
    }

    /** Resolves a stored clip_name (basename in diary_clips/ or fallback in dashcam keep/). */
    public static File resolveClip(Context ctx, String clipName) {
        if (clipName == null || clipName.trim().isEmpty()) return null;
        if (clipName.contains("/") || clipName.contains("\\") || clipName.contains("..")) return null;
        File f = new File(dir(ctx), clipName);
        if (f.exists()) return f;
        File kept = new File(Clips.keepDir(ctx), clipName);
        if (kept.exists()) return kept;
        return null;
    }

    public static void deleteClip(Context ctx, String clipName) {
        if (clipName == null || clipName.trim().isEmpty()) return;
        // clip_name can arrive through a backup merge: never follow a path.
        if (clipName.contains("/") || clipName.contains("\\") || clipName.contains("..")) return;
        File f = new File(dir(ctx), clipName);
        FileOps.deleteQuietly(f);
        File vtt = new File(dir(ctx), Clips.name(f) + ".vtt");
        FileOps.deleteQuietly(vtt);
    }

    /** Finds the closed dashcam clip covering targetWallMs and extracts a lossless
     * 5-second slice into diary_clips/ along with its time-shifted .vtt telemetry
     * sidecar. Returns null while the covering segment is still recording; the
     * caller retries once it is closed.
     * Must be called off the UI thread. Returns the saved basename, or null on failure. */
    public static String captureFiveSecondClip(Context ctx, long targetWallMs, String uuid) {
        List<Clips.Clip> all = Clips.list(ctx);
        Clips.Clip match = findMatchingClip(all, targetWallMs);
        if (match == null || match.mp4 == null || !match.mp4.exists()) {
            Log.i(CarAccess.TAG, "diary clip: no closed clip covering ts=" + targetWallMs
                + " (total clips=" + (all == null ? 0 : all.size())
                + ", liveCovering=" + hasLiveSegmentCovering(all, targetWallMs) + ")");
            return null;
        }

        long durMs = effectiveDurationMs(match);
        long offsetMs = computeOffsetMs(match.whenMs, (int) (durMs / 1000L), targetWallMs);
        long startUs = Math.max(0L, (offsetMs - PRE_MS) * 1000L);
        long endUs = (offsetMs + POST_MS) * 1000L;

        String stem = "incident_" + uuid.substring(0, Math.min(8, uuid.length()));
        String outName = stem + ".mp4";
        File outFile = new File(dir(ctx), outName);
        long basePtsUs = trimMp4(match.mp4, outFile, startUs, endUs);
        if (basePtsUs >= 0L && outFile.exists() && outFile.length() > 1024) {
            if (match.vtt != null && match.vtt.exists()) {
                File outVtt = new File(dir(ctx), stem + ".vtt");
                trimVtt(match.vtt, outVtt, basePtsUs, endUs);
            }
            Log.i(CarAccess.TAG, "diary clip: saved " + outName + " (" + (outFile.length() / 1024)
                + " KB) from " + match.mp4.getName() + " offset=" + (offsetMs / 1000L) + "s");
            return outName;
        }
        Log.w(CarAccess.TAG, "diary clip: trim produced empty output from " + match.mp4.getName());
        FileOps.deleteQuietly(outFile);
        return null;
    }

    /** True when a dashcam segment covering targetWallMs is currently RECORDING (.mp4.tmp). */
    public static boolean hasLiveSegmentCovering(Context ctx, long targetWallMs) {
        return hasLiveSegmentCovering(Clips.list(ctx), targetWallMs);
    }

    static boolean hasLiveSegmentCovering(List<Clips.Clip> clips, long targetWallMs) {
        if (clips == null) return false;
        for (Clips.Clip c : clips) {
            if (c.kind != Clips.Kind.RECORDING) continue;
            if (targetWallMs >= c.whenMs - 5_000L && targetWallMs <= c.whenMs + 6 * 60_000L) {
                return true;
            }
        }
        return false;
    }

    /** Estimates clip duration without relying solely on VTT cue count (which can stop early). */
    private static long effectiveDurationMs(Clips.Clip c) {
        long vttMs = c.seconds > 0 ? c.seconds * 1000L : 0L;
        long mtimeMs = (c.mp4 != null && c.mp4.lastModified() > c.whenMs)
            ? (c.mp4.lastModified() - c.whenMs) : 0L;
        if (mtimeMs > 10 * 60_000L) mtimeMs = 0L; // ignore skewed mtime
        long best = Math.max(vttMs, mtimeMs);
        return best > 5_000L ? best : 5 * 60_000L;
    }

    /** Pure helper: picks the closed clip whose span covers targetWallMs, else null.
     * There is no "newest clip" fallback: that showed footage from minutes before
     * the event when the covering segment was still recording. */
    static Clips.Clip findMatchingClip(List<Clips.Clip> clips, long targetWallMs) {
        if (clips == null || clips.isEmpty()) return null;
        for (Clips.Clip c : clips) {
            if (!c.playable()) continue;
            long durMs = effectiveDurationMs(c);
            if (targetWallMs >= c.whenMs - 2_000L && targetWallMs <= c.whenMs + durMs + 2_000L) {
                return c;
            }
        }
        return null;
    }

    /** Pure helper: offset in ms inside the clip for targetWallMs. If target is past the
     * clip end, anchors near the end of the clip so the last 5 seconds are kept. */
    static long computeOffsetMs(long clipStartWallMs, int clipSeconds, long targetWallMs) {
        long durMs = clipSeconds > 0 ? clipSeconds * 1000L : 5 * 60_000L;
        long rel = targetWallMs - clipStartWallMs;
        if (rel < 0) return Math.min(PRE_MS, durMs);
        if (rel > durMs) return Math.max(0L, durMs - POST_MS);
        return rel;
    }

    /** Trims video from startUs..endUs and returns the first written sample's
     * original PTS (basePtsUs >= 0) so the .vtt sidecar can be time-shifted to
     * match the exact sync frame, or -1 on failure. */
    private static long trimMp4(File src, File dst, long startUs, long endUs) {
        MediaExtractor extractor = new MediaExtractor();
        MediaMuxer muxer = null;
        boolean started = false;
        try {
            extractor.setDataSource(src.getAbsolutePath());
            int videoTrack = -1;
            MediaFormat videoFmt = null;
            for (int i = 0; i < extractor.getTrackCount(); i++) {
                MediaFormat fmt = extractor.getTrackFormat(i);
                String mime = fmt.getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("video/")) {
                    videoTrack = i;
                    videoFmt = fmt;
                    break;
                }
            }
            if (videoTrack < 0) return -1L;
            extractor.selectTrack(videoTrack);
            extractor.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);

            muxer = new MediaMuxer(dst.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            int dstTrack = muxer.addTrack(videoFmt);
            muxer.start();
            started = true;

            int bufSize = BUF_SIZE;
            if (videoFmt.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
                bufSize = Math.max(bufSize, videoFmt.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE));
            }
            ByteBuffer buf = ByteBuffer.allocate(bufSize);
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            long basePts = -1L;
            long lastWrittenPts = -1L;
            int frames = 0;
            while (true) {
                int size = extractor.readSampleData(buf, 0);
                if (size < 0) break;
                long pts = extractor.getSampleTime();
                if (pts < 0) break;
                if (basePts < 0) basePts = pts;
                if (pts > endUs && frames > 0) break;

                long relPts = Math.max(0L, pts - basePts);
                if (lastWrittenPts >= 0 && relPts <= lastWrittenPts) {
                    relPts = lastWrittenPts + 1L;
                }
                info.offset = 0;
                info.size = size;
                info.presentationTimeUs = relPts;
                int flags = extractor.getSampleFlags();
                info.flags = (flags & MediaExtractor.SAMPLE_FLAG_SYNC) != 0
                    ? MediaCodec.BUFFER_FLAG_KEY_FRAME : 0;
                muxer.writeSampleData(dstTrack, buf, info);
                lastWrittenPts = relPts;
                frames++;
                extractor.advance();
            }
            return frames > 0 ? basePts : -1L;
        } catch (Throwable t) {
            Log.w(CarAccess.TAG, "diary clip trim failed: " + t);
            return -1L;
        } finally {
            try { extractor.release(); } catch (Throwable ignored) {}
            if (muxer != null) {
                try { if (started) muxer.stop(); } catch (Throwable ignored) {}
                try { muxer.release(); } catch (Throwable ignored) {}
            }
        }
    }

    /** Slices a WebVTT telemetry sidecar to [basePtsUs, endUs] and shifts cue
     * timestamps by -basePtsUs so subtitles stay in sync with the trimmed MP4.
     * Pure Java (unit-tested on desktop JVM). */
    static boolean trimVtt(File srcVtt, File dstVtt, long basePtsUs, long endUs) {
        if (srcVtt == null || !srcVtt.isFile() || dstVtt == null || basePtsUs < 0L) return false;
        int written = 0;
        StringBuilder out = new StringBuilder("WEBVTT\n\n");
        try (java.io.BufferedReader r = new java.io.BufferedReader(
                new java.io.InputStreamReader(new java.io.FileInputStream(srcVtt), java.nio.charset.StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                int arrow = line.indexOf(" --> ");
                if (arrow < 0) continue;
                long fromUs = parseVttUs(line.substring(0, arrow).trim());
                long toUs = parseVttUs(line.substring(arrow + 5).trim());
                StringBuilder text = new StringBuilder();
                String body;
                while ((body = r.readLine()) != null && !body.trim().isEmpty()) {
                    if (text.length() > 0) text.append('\n');
                    text.append(body);
                }
                if (fromUs < 0 || toUs <= fromUs || text.length() == 0) continue;
                if (toUs <= basePtsUs || fromUs > endUs) continue;
                long relFrom = Math.max(0L, fromUs - basePtsUs);
                long relTo = Math.max(relFrom + 1_000L, Math.min(toUs, endUs) - basePtsUs);
                out.append(formatVttUs(relFrom)).append(" --> ").append(formatVttUs(relTo))
                   .append('\n').append(text).append("\n\n");
                written++;
            }
        } catch (Throwable t) {
            return false;
        }
        if (written == 0) return false;
        try (java.io.OutputStreamWriter w = new java.io.OutputStreamWriter(
                new java.io.FileOutputStream(dstVtt), java.nio.charset.StandardCharsets.UTF_8)) {
            w.write(out.toString());
            return true;
        } catch (Throwable t) {
            FileOps.deleteQuietly(dstVtt);
            return false;
        }
    }

    static long parseVttUs(String ts) {
        if (ts == null) return -1L;
        int space = ts.indexOf(' ');
        if (space >= 0) ts = ts.substring(0, space);
        String[] parts = ts.split(":");
        if (parts.length < 2 || parts.length > 3) return -1L;
        try {
            long h = parts.length == 3 ? Long.parseLong(parts[0]) : 0L;
            long m = Long.parseLong(parts[parts.length - 2]);
            String secStr = parts[parts.length - 1];
            int dot = secStr.indexOf('.');
            long s = dot < 0 ? Long.parseLong(secStr) : Long.parseLong(secStr.substring(0, dot));
            long ms = 0L;
            if (dot >= 0) {
                StringBuilder frac = new StringBuilder(secStr.substring(dot + 1));
                while (frac.length() < 3) frac.append('0');
                ms = Long.parseLong(frac.substring(0, 3));
            }
            return ((h * 3600L + m * 60L + s) * 1000L + ms) * 1000L;
        } catch (NumberFormatException e) {
            return -1L;
        }
    }

    static String formatVttUs(long us) {
        long ms = Math.max(0L, us / 1000L);
        long h = ms / 3_600_000L;
        long m = (ms / 60_000L) % 60L;
        long s = (ms / 1_000L) % 60L;
        long f = ms % 1_000L;
        return String.format(java.util.Locale.US, "%02d:%02d:%02d.%03d", h, m, s, f);
    }
}
