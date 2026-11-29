package com.geely.modehelper;

import java.io.File;
import java.nio.file.Files;

/** Small dependency-free test runner for {@link RecorderState}. The format
 * is a contract with Drive Assist's Clips.liveStem (ClipsTest writes the
 * same text), so it is pinned byte for byte. */
public final class RecorderStateTest {
    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }

    public static void main(String[] args) throws Exception {
        File d = Files.createTempDirectory("state").toFile();
        RecorderState.write(d, "recording", "dash_1", 1234, null);
        String s = new String(Files.readAllBytes(new File(d, "recorder.state").toPath()), "UTF-8");
        check(s.equals("state=recording\nstem=dash_1\nbeat=1234\nerror=\n"), "format: " + s);
        check(!new File(d, "recorder.state.tmp").exists(), "temp file left behind");

        RecorderState.write(d, "stopped", "", 5678, "codec\nerror");
        s = new String(Files.readAllBytes(new File(d, "recorder.state").toPath()), "UTF-8");
        check(s.equals("state=stopped\nstem=\nbeat=5678\nerror=codec error\n"), "error not one line: " + s);

        RecorderState.write(d, "manual", "dash_2_manual", 9000, null, "events", 8500);
        s = new String(Files.readAllBytes(new File(d, "recorder.state").toPath()), "UTF-8");
        check(s.equals("state=manual\nstem=dash_2_manual\nbeat=9000\nerror=\nmode=events\nmanual_since=8500\n"),
            "extended format: " + s);

        RecorderState.write(d, "standby", "", 9100, null, "events", 0);
        s = new String(Files.readAllBytes(new File(d, "recorder.state").toPath()), "UTF-8");
        check(s.equals("state=standby\nstem=\nbeat=9100\nerror=\nmode=events\n"),
            "standby format: " + s);

        System.out.println("RecorderStateTest OK");
    }
}
