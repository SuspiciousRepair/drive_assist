package com.geely.drivemem.util;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class DiaryClipTrimmerVttTest {

    @Test public void trimsAndShiftsWebVttCuesToMatchBasePts() throws Exception {
        File dir = Files.createTempDirectory("vtt-trim").toFile();
        File src = new File(dir, "dash_20261128_120000.vtt");
        File dst = new File(dir, "incident_12345678.vtt");

        String sample = "WEBVTT\n\n"
            + "00:00:10.000 --> 00:00:11.000\n12:00:10 · 40 km/h · D\n\n"
            + "00:00:11.000 --> 00:00:12.000\n12:00:11 · 45 km/h ↑ · D\n\n"
            + "00:00:12.000 --> 00:00:13.000\n12:00:12 · 42 km/h ↓ · D · IMPACT FRONT 1.1g\n\n"
            + "00:00:13.000 --> 00:00:14.000\n12:00:13 · 28 km/h ↓↓ · D · BRAKE\n\n"
            + "00:00:18.000 --> 00:00:19.000\n12:00:18 · 10 km/h · D\n\n";
        Files.write(src.toPath(), sample.getBytes(StandardCharsets.UTF_8));

        // Trim from 11.0 s (basePtsUs) to 14.0 s (endUs)
        assertTrue(DiaryClipTrimmer.trimVtt(src, dst, 11_000_000L, 14_000_000L));
        String out = new String(Files.readAllBytes(dst.toPath()), StandardCharsets.UTF_8);

        assertTrue(out.startsWith("WEBVTT\n\n"));
        assertFalse(out.contains("12:00:10"));
        assertTrue(out.contains("00:00:00.000 --> 00:00:01.000\n12:00:11 · 45 km/h ↑ · D"));
        assertTrue(out.contains("00:00:01.000 --> 00:00:02.000\n12:00:12 · 42 km/h ↓ · D · IMPACT FRONT 1.1g"));
        assertTrue(out.contains("00:00:02.000 --> 00:00:03.000\n12:00:13 · 28 km/h ↓↓ · D · BRAKE"));
        assertFalse(out.contains("12:00:18"));
    }

    @Test public void parseAndFormatRoundTrip() {
        assertEquals(65_250_000L, DiaryClipTrimmer.parseVttUs("00:01:05.250"));
        assertEquals("00:01:05.250", DiaryClipTrimmer.formatVttUs(65_250_000L));
        assertEquals(5_500_000L, DiaryClipTrimmer.parseVttUs("00:05.5"));
    }
}
