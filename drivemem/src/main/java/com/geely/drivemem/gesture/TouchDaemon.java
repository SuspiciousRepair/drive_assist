package com.geely.drivemem.gesture;

import android.net.LocalServerSocket;
import android.net.LocalSocket;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * The gesture reader for the screens of OTHER apps (map, music, CarPlay).
 *
 * On Android 9 an app never sees a touch that goes to another app, so this
 * runs as root, outside any app: modehelper starts it through the local root
 * adb shell, with this apk as its class path:
 *
 *   CLASSPATH=&lt;drivemem base.apk&gt; app_process /system/bin \
 *       com.geely.drivemem.gesture.TouchDaemon --height 1080
 *
 * It only READS the touch chip (/dev/input/eventN, found by name). It cannot
 * take a touch away from the app on screen, so that app gets the fingers too.
 * It runs the same {@link FingerGestures} as our own screens and writes one
 * line per gesture, "g swipe3_up", to every client of the abstract socket
 * {@link #SOCKET}. Drive Assist ({@link GestureLink}) is the only client it
 * expects, and it checks that the socket's owner is root. The reader does no
 * car I/O and keeps no settings: Drive Assist decides what each gesture does.
 *
 * It exits when its apk is gone (Drive Assist was updated: the path changes)
 * and modehelper starts it again from the new apk.
 */
public final class TouchDaemon {
    public static final String SOCKET = "drive_assist_gestures";
    /** The process name, for pidof and kill (app_process --nice-name). */
    public static final String NICE_NAME = "da_gestures";

    private static final List<OutputStream> clients = new CopyOnWriteArrayList<>();

    private TouchDaemon() {}

    public static void main(String[] args) throws Exception {
        int height = 1080;
        for (int i = 0; i + 1 < args.length; i++) {
            if ("--height".equals(args[i])) height = Integer.parseInt(args[i + 1]);
        }
        String dev = findTouchscreen();
        if (dev == null) { System.err.println("da_gestures: no touchscreen"); System.exit(2); }

        LocalServerSocket server;
        try { server = new LocalServerSocket(SOCKET); }
        catch (IOException e) { System.err.println("da_gestures: already running"); System.exit(3); return; }

        watchApk();
        Thread accept = new Thread(() -> acceptLoop(server), "accept");
        accept.setDaemon(true);
        accept.start();

        System.err.println("da_gestures: reading " + dev + ", height " + height);
        read(dev, height);
    }

    /** /proc/bus/input/devices: the eventN of the first device named "...touch...". */
    static String findTouchscreen() throws IOException {
        try (BufferedReader r = new BufferedReader(new java.io.InputStreamReader(
                new java.io.FileInputStream("/proc/bus/input/devices"), java.nio.charset.StandardCharsets.UTF_8))) {
            return parseTouchscreen(r);
        }
    }

    public static String parseTouchscreen(BufferedReader r) throws IOException {
        boolean touch = false;
        for (String line; (line = r.readLine()) != null; ) {
            if (line.startsWith("I:")) touch = false;
            else if (line.startsWith("N:")) touch = line.toLowerCase(java.util.Locale.ROOT).contains("touch");
            else if (line.startsWith("H:") && touch) {
                for (String tok : line.substring(line.indexOf('=') + 1).trim().split("\\s+")) {
                    if (tok.matches("event[0-9]+")) return "/dev/input/" + tok;
                }
            }
        }
        return null;
    }

    private static void read(String dev, int height) throws IOException {
        // struct input_event on arm64: timeval (2 x 8 bytes), type u16, code u16, value s32.
        final int size = 24;
        FingerGestures gestures = new FingerGestures();
        SlotTracker tracker = new SlotTracker();
        long[] nowMs = {0};
        SlotTracker.Sink sink = (action, fingers, x, y) -> {
            int r = gestures.feed(action, fingers, x, y, height, nowMs[0]);
            if (FingerGestures.isGesture(r)) {
                send("g " + FingerGestures.name(r) + "\n");
                System.err.println("da_gestures: " + FingerGestures.name(r));   // to /dev/null when modehelper starts it
            }
        };
        byte[] buf = new byte[size * 64];
        ByteBuffer b = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN);
        try (InputStream in = new FileInputStream(dev)) {
            int have = 0;
            while (true) {
                int n = in.read(buf, have, buf.length - have);
                if (n < 0) throw new IOException("touchscreen closed");
                have += n;
                int whole = have - have % size;
                for (int off = 0; off < whole; off += size) {
                    long sec = b.getLong(off), usec = b.getLong(off + 8);
                    int type = b.getShort(off + 16) & 0xffff, code = b.getShort(off + 18) & 0xffff;
                    int value = b.getInt(off + 20);
                    nowMs[0] = sec * 1000 + usec / 1000;
                    tracker.raw(type, code, value, sink);
                }
                System.arraycopy(buf, whole, buf, 0, have - whole);
                have -= whole;
            }
        }
    }

    private static void acceptLoop(LocalServerSocket server) {
        while (true) {
            try {
                LocalSocket s = server.accept();
                OutputStream o = s.getOutputStream();
                o.write("hello 1\n".getBytes(StandardCharsets.US_ASCII));
                clients.add(o);
            } catch (IOException e) {
                try { Thread.sleep(1000); } catch (InterruptedException ignored) {}
            }
        }
    }

    private static void send(String line) {
        byte[] bytes = line.getBytes(StandardCharsets.US_ASCII);
        for (OutputStream o : clients) {
            try { o.write(bytes); o.flush(); }
            catch (IOException e) { clients.remove(o); try { o.close(); } catch (IOException ignored) {} }
        }
    }

    /** Exits once the apk this runs from is gone (Drive Assist was updated). */
    private static void watchApk() {
        String cp = System.getenv("CLASSPATH");
        if (cp == null || cp.isEmpty()) return;
        final File apk = new File(cp.split(":")[0]);
        Thread t = new Thread(() -> {
            while (true) {
                try { Thread.sleep(30_000); } catch (InterruptedException ignored) {}
                if (!apk.exists()) { System.err.println("da_gestures: apk replaced, exiting"); System.exit(0); }
            }
        }, "apk-watch");
        t.setDaemon(true);
        t.start();
    }
}
