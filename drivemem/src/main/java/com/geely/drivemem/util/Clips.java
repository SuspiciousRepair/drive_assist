package com.geely.drivemem.util;

import android.content.Context;

import java.io.BufferedReader;
import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** Access to dashcam video clips.
 *
 * Clips are written by modehelper (DashRecorder); this class lists, holds, and deletes them.
 * Clips live in the app's own external files directory, requiring no storage permission.
 * See docs/DASHCAM.md for details.
 */
public final class Clips {

    // Held clips are moved into keep/ directory and never deleted by the ring buffer,
    // though they still count toward the total storage budget.
    public static final String KEEP = "keep";

    // How recently a .mp4.tmp must have been touched to count as "being recorded"
    // rather than "left behind by a crash". The recorder writes several times a
    // second, so anything colder than this is not being written by anyone.
    private static final long LIVE_MS = 15_000;

    private static final ThreadLocal<SimpleDateFormat> STAMP =
        ThreadLocal.withInitial(() -> new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US));
    private static final ThreadLocal<SimpleDateFormat> SHOWN =
        ThreadLocal.withInitial(() -> new SimpleDateFormat("d MMM  HH:mm", Locale.getDefault()));

    /** Clip state: DONE (playable), RECORDING (being written), or ORPHAN (incomplete). */
    public enum Kind {
        DONE,       // closed, playable
        RECORDING,  // .mp4.tmp — being written right now, no moov atom yet
        ORPHAN      // .h264 with no .mp4 beside it: a segment that never closed
    }

    /** Semantic class of a clip, decoded from its filename suffix. */
    public enum ClipType {
        DRIVE,           // ordinary continuous segment
        PARKED,          // _park: parked motion detection
        VALET,           // _valet: recorded while Valet mode active
        MANUAL,          // _manual: user-triggered long recording (auto-held)
        EMERGENCY_BRAKE, // _brake: emergency braking / AEB / panic stop
        IMPACT,          // _jolt[_front|_rear|_left|_right|_bump]: IMU impact
        CRASH,           // _crash: crash / airbag output
        DIARY            // the short clip of a Car Diary entry (diary_clips/, see DiaryClipTrimmer)
    }

    /** General direction of an IMU impact, when known. */
    public enum Direction { NONE, BUMP, FRONT, REAR, LEFT, RIGHT }

    /** Live recorder snapshot parsed from dashcam/recorder.state. */
    public static final class Status {
        public final String state;       // recording | manual | watching | standby | paused_park | stopped
        public final String stem;
        public final String mode;        // off | events | continuous | "" (legacy helper)
        public final String error;
        public final long beatMs;
        public final long manualSinceMs;
        public final boolean fresh;

        Status(String state, String stem, String mode, String error,
               long beatMs, long manualSinceMs, boolean fresh) {
            this.state = state == null ? "" : state;
            this.stem = stem == null ? "" : stem;
            this.mode = mode == null ? "" : mode;
            this.error = error == null ? "" : error;
            this.beatMs = beatMs;
            this.manualSinceMs = manualSinceMs;
            this.fresh = fresh;
        }

        public boolean isManual() { return fresh && "manual".equals(state); }
        public boolean isWriting() { return fresh && ("recording".equals(state) || "manual".equals(state)); }
        public boolean isPausedPark() { return fresh && "paused_park".equals(state); }
        public boolean isStandby() { return fresh && "standby".equals(state); }
        public boolean isWatching() { return fresh && "watching".equals(state); }
    }

    /** A dashcam video clip with metadata. */
    public static final class Clip {
        public final File mp4, vtt, thumb;
        public final Kind kind;
        public final ClipType type;
        public final Direction direction;
        public final boolean held;
        public final long bytes;
        public final long whenMs;
        public final int seconds;      // from the sidecar; -1 when there is none
        public final boolean valet;
        /** Recorded in Park because something moved (the recorder names
         * those `_park`). A label only: the recorder never holds a clip. */
        public final boolean motion;

        Clip(File mp4, boolean held, Kind kind) { this(mp4, held, kind, false); }

        Clip(File mp4, boolean held, Kind kind, boolean diary) {
            this.mp4 = mp4;
            this.held = held;
            this.kind = kind;
            String stem = stemOf(mp4);
            this.vtt = new File(mp4.getParentFile(), stem + ".vtt");
            // Written once by the recorder at segment close, never here: opening a
            // 600 MB container per row is what this whole class avoids.
            this.thumb = new File(mp4.getParentFile(), stem + ".jpg");
            this.bytes = mp4.length();
            this.whenMs = parseStamp(stem, mp4.lastModified());
            this.type = diary ? ClipType.DIARY : parseType(stem);
            this.direction = parseDirection(stem);
            this.valet = type == ClipType.VALET;
            this.motion = type == ClipType.PARKED;
            this.seconds = cueCount(this.vtt);
        }

        public boolean isEvent() {
            return type == ClipType.MANUAL || type == ClipType.EMERGENCY_BRAKE
                || type == ClipType.IMPACT || type == ClipType.CRASH;
        }

        public String title() { return SHOWN.get().format(new Date(whenMs)); }

        public boolean playable() { return kind == Kind.DONE; }

        public String subtitle() {
            StringBuilder b = new StringBuilder();
            if (seconds > 0) b.append(seconds / 60).append(':')
                              .append(String.format(Locale.US, "%02d", seconds % 60));
            else b.append("--:--");
            b.append(" · ").append(mb(bytes));
            if (kind == Kind.DONE && !vtt.exists()) b.append(" · (no data)");
            return b.toString();
        }
    }

    static String stemOf(File f) {
        String n = f.getName();
        if (n.endsWith(".mp4.tmp")) return n.substring(0, n.length() - 8);
        return name(f);
    }

    public static ClipType parseType(String stem) {
        if (stem == null) return ClipType.DRIVE;
        if (stem.endsWith("_manual")) return ClipType.MANUAL;
        if (stem.endsWith("_brake")) return ClipType.EMERGENCY_BRAKE;
        if (stem.endsWith("_crash")) return ClipType.CRASH;
        if (stem.endsWith("_jolt") || stem.endsWith("_jolt_bump")
                || stem.endsWith("_jolt_front") || stem.endsWith("_jolt_rear")
                || stem.endsWith("_jolt_left") || stem.endsWith("_jolt_right")) {
            return ClipType.IMPACT;
        }
        if (stem.endsWith("_valet")) return ClipType.VALET;
        if (stem.endsWith("_park")) return ClipType.PARKED;
        return ClipType.DRIVE;
    }

    public static Direction parseDirection(String stem) {
        if (stem == null) return Direction.NONE;
        if (stem.endsWith("_jolt_bump")) return Direction.BUMP;
        if (stem.endsWith("_jolt_front")) return Direction.FRONT;
        if (stem.endsWith("_jolt_rear")) return Direction.REAR;
        if (stem.endsWith("_jolt_left")) return Direction.LEFT;
        if (stem.endsWith("_jolt_right")) return Direction.RIGHT;
        return Direction.NONE;
    }

    // WHETHER THE RECORDER IS RUNNING, asked of the disk rather than of
    // modehelper (a different process with no state to query).
    //
    // recorder.state first. A live .mp4.tmp alone is not enough: in Park with
    // Park monitoring armed or in Events standby the recorder is on but writes
    // NO segment until triggered, so the state file is authoritative.
    public static boolean recording(Context c) {
        Boolean s = recorderOn(dir(c), System.currentTimeMillis());
        if (s != null) return s;
        for (Clip x : list(c)) if (x.kind == Kind.RECORDING) return true;
        return false;
    }

    /** Full live status parsed from recorder.state, or null when missing/unreadable. */
    public static Status recorderStatus(Context c) {
        return recorderStatus(dir(c), System.currentTimeMillis());
    }

    static Status recorderStatus(File dir, long nowMs) {
        String[] st = readState(dir);
        if (st == null || st[0] == null) return null;
        long beat = parseLong(st[2], 0L);
        long manualSince = parseLong(st[5], 0L);
        boolean fresh = !"stopped".equals(st[0]) && Math.abs(nowMs - beat) <= BEAT_MS;
        return new Status(st[0], st[1], st[4], st[3], beat, manualSince, fresh);
    }

    /** Resolved active mode from recorder.state ("off" | "events" | "continuous"),
     * or null when the state file is absent or stale. */
    static String recorderMode(File dir, long nowMs) {
        Status s = recorderStatus(dir, nowMs);
        if (s == null) return null;
        if ("stopped".equals(s.state) || "light".equals(s.state)) {
            return "off".equals(s.mode) || s.mode.isEmpty() ? "off" : s.mode;
        }
        if (!s.fresh) return null;
        if ("off".equals(s.mode) || "events".equals(s.mode) || "continuous".equals(s.mode)) {
            return s.mode;
        }
        // Older modehelper without mode= line: infer from state.
        if ("standby".equals(s.state) || "paused_park".equals(s.state)) return "events";
        if ("recording".equals(s.state) || "watching".equals(s.state) || "manual".equals(s.state)) return "continuous";
        return null;
    }

    /** What recorder.state says: TRUE for recording, manual, watching, standby,
     * or paused_park with a fresh beat; FALSE for stopped; null when missing/stale. */
    static Boolean recorderOn(File dir, long nowMs) {
        Status s = recorderStatus(dir, nowMs);
        if (s == null) return null;
        if ("stopped".equals(s.state) || "light".equals(s.state)) return Boolean.FALSE;
        if (!"recording".equals(s.state) && !"watching".equals(s.state)
                && !"standby".equals(s.state) && !"paused_park".equals(s.state)
                && !"manual".equals(s.state)) return null;
        return s.fresh ? Boolean.TRUE : null;
    }

    // After a tap on the switch/mode pills, how long to show what was asked for
    // instead of the disk. Starting takes seconds (camera, encoder, first key
    // frame), and recorder.state is rewritten only every 5 s.
    public static final long ASK_GRACE_MS = 10_000;
    /** When the screen looks again after a tap: just past the grace, so the
     * control then shows the real state. */
    public static final long RECHECK_MS = ASK_GRACE_MS + 500;
    private static volatile long askedAtMs;
    private static volatile boolean askedOn;
    private static volatile String askedModeStr;

    public static void asked(boolean on) {
        askedMode(on ? "continuous" : "off");
    }

    public static void askedMode(String mode) {
        askedModeStr = mode;
        askedOn = !"off".equals(mode);
        askedAtMs = System.currentTimeMillis();
    }

    /** The Record switch's position: the request for ASK_GRACE_MS after a tap,
     * then the real state. */
    public static boolean shownOn(Context c) {
        return shown(askedAtMs, askedOn, System.currentTimeMillis(), () -> recording(c));
    }

    /** The Dashcam mode selector's position: requested mode during grace, then
     * live recorder.state mode, falling back to saved Prefs when state is absent. */
    public static String shownMode(Context c) {
        return shownMode(askedAtMs, askedModeStr, System.currentTimeMillis(), () -> {
            String live = recorderMode(dir(c), System.currentTimeMillis());
            return live != null ? live : Prefs.getDashcamMode(c);
        });
    }

    static boolean shown(long askedAt, boolean askedOn, long nowMs, java.util.function.BooleanSupplier live) {
        long age = nowMs - askedAt;
        if (askedAt > 0 && age >= 0 && age < ASK_GRACE_MS) return askedOn;
        return live.getAsBoolean();
    }

    static String shownMode(long askedAt, String requested, long nowMs, java.util.function.Supplier<String> live) {
        long age = nowMs - askedAt;
        if (askedAt > 0 && requested != null && age >= 0 && age < ASK_GRACE_MS) return requested;
        return live.get();
    }

    public static File dir(Context c) {
        File d = new File(c.getExternalFilesDir(null), "dashcam");
        FileOps.ensureDir(d);
        return d;
    }

    public static File keepDir(Context c) {
        File d = new File(dir(c), KEEP);
        FileOps.ensureDir(d);
        return d;
    }

    // Newest first, held clips mixed in by time rather than pinned to the top:
    // you look for a clip by WHEN it happened, and holding it does not change
    // when it happened.
    public static List<Clip> list(Context c) {
        applyPendingHolds(c);
        List<Clip> out = new ArrayList<>();
        collect(dir(c), false, out);
        collect(keepDir(c), true, out);
        Collections.sort(out, new Comparator<Clip>() {
            @Override public int compare(Clip a, Clip b) { return Long.compare(b.whenMs, a.whenMs); }
        });
        return out;
    }

    /** {@link #list} and the short Car Diary clips, for the Clips screen
     * only: the other readers match a clip to a time by its name, and a
     * diary clip is named after its diary entry. */
    public static List<Clip> listWithDiary(Context c) {
        List<Clip> out = list(c);
        File[] fs = DiaryClipTrimmer.dir(c).listFiles();
        if (fs != null) {
            for (File f : fs) {
                if (f.isFile() && f.getName().endsWith(".mp4")) out.add(new Clip(f, false, Kind.DONE, true));
            }
        }
        Collections.sort(out, new Comparator<Clip>() {
            @Override public int compare(Clip a, Clip b) { return Long.compare(b.whenMs, a.whenMs); }
        });
        return out;
    }

    // ---- holding a clip that is STILL RECORDING ----
    //
    // hold() itself must not touch a RECORDING clip: its mp4 field is the
    // live .mp4.tmp DashRecorder is still writing several times a second, and
    // moving it out from under that process would not corrupt the write (a
    // rename does not disturb an already-open file descriptor on the same
    // filesystem) but WOULD break the finalize step at segment close —
    // DashRecorder renames .mp4.tmp -> .mp4 using the path it opened the file
    // at, a plain in-memory File/path string, not a live handle, so a move
    // done from over here leaves nothing at the path it goes looking for.
    //
    // So the intent is remembered instead, as an empty sidecar file next to
    // the recording — cheap, and it survives Drive Assist's own process restarting
    // mid-recording, which a purely in-memory flag would not. Every list()
    // call (i.e. every time the Clips screen is looked at) sweeps pending
    // markers and promotes any whose segment has actually closed since.
    private static final String PENDING_SUFFIX = ".hold";

    private static String recordingStem(Clip c) {
        String n = c.mp4.getName();
        return n.endsWith(".mp4.tmp") ? n.substring(0, n.length() - 8) : name(c.mp4);
    }

    public static void markPending(Context c, Clip recording) {
        try {
            File marker = new File(dir(c), recordingStem(recording) + PENDING_SUFFIX);
            if (!marker.createNewFile() && !marker.exists()) {
                android.util.Log.w(com.geely.drivemem.car.CarAccess.TAG, "clips: could not mark pending " + marker.getName());
            }
        } catch (java.io.IOException e) {
            android.util.Log.w(com.geely.drivemem.car.CarAccess.TAG, "clips: markPending failed: " + e);
        }
    }

    public static void clearPending(Context c, Clip recording) {
        FileOps.deleteQuietly(new File(dir(c), recordingStem(recording) + PENDING_SUFFIX));
    }

    public static boolean isPending(Context c, Clip recording) {
        return new File(dir(c), recordingStem(recording) + PENDING_SUFFIX).exists();
    }

    // A marker whose segment has not closed yet (no .mp4 beside it) is left
    // alone for next time — that is the normal case on every call but the
    // last one before the recording actually finishes.
    private static void applyPendingHolds(Context c) {
        File[] fs = dir(c).listFiles();
        if (fs == null) return;
        for (File f : fs) {
            if (!f.isFile() || !f.getName().endsWith(PENDING_SUFFIX)) continue;
            String stem = f.getName().substring(0, f.getName().length() - PENDING_SUFFIX.length());
            File mp4 = new File(dir(c), stem + ".mp4");
            if (mp4.exists()) {
                hold(c, new Clip(mp4, false, Kind.DONE), true);
                FileOps.deleteQuietly(f);
            } else if (stale(dir(c), stem)) {
                FileOps.deleteQuietly(f);
            }
        }
    }

    // A marker with nothing left to keep: no clip, no live recording, no
    // orphan to recover. The ring buffer used to evict held clips before
    // they were promoted, and each one left one of these behind forever.
    static boolean stale(File dir, String stem) {
        for (String ext : new String[] {".mp4", ".mp4.tmp", ".h264"})
            if (new File(dir, stem + ext).exists()) return false;
        return true;
    }

    // THE SEGMENT MODEHELPER HAS OPEN, from its recorder.state (see
    // RecorderState there): state=recording, and a beat in the last BEAT_MS.
    // The mtime test below cannot tell a stalled recording (EVS stopped
    // delivering frames, files cold) from crash debris; this can, so the live
    // segment is never offered for recovery out from under the recorder.
    static final long BEAT_MS = 30_000;

    public static String liveStem(File dir, long nowMs) {
        Status s = recorderStatus(dir, nowMs);
        if (s == null || !s.isWriting() || s.stem.isEmpty()) return null;
        return s.stem;
    }

    // recorder.state as {state, stem, beat, error, mode, manual_since};
    // null when there is no file or it cannot be read.
    private static String[] readState(File dir) {
        File f = new File(dir, "recorder.state");
        if (!f.isFile()) return null;
        String state = null, stem = null, error = "", mode = "";
        long beat = 0, manualSince = 0;
        try (BufferedReader r = new BufferedReader(new java.io.InputStreamReader(
                new java.io.FileInputStream(f), java.nio.charset.StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                int eq = line.indexOf('=');
                if (eq < 0) continue;
                String k = line.substring(0, eq), v = line.substring(eq + 1);
                if (k.equals("state")) state = v;
                else if (k.equals("stem")) stem = v;
                else if (k.equals("beat")) beat = parseLong(v, 0L);
                else if (k.equals("error")) error = v;
                else if (k.equals("mode")) mode = v;
                else if (k.equals("manual_since")) manualSince = parseLong(v, 0L);
            }
        } catch (java.io.IOException e) { return null; }
        return new String[] {state, stem, String.valueOf(beat), error, mode, String.valueOf(manualSince)};
    }

    private static long parseLong(String s, long def) {
        if (s == null || s.isEmpty()) return def;
        try { return Long.parseLong(s); } catch (NumberFormatException e) { return def; }
    }

    private static void collect(File d, boolean held, List<Clip> out) {
        File[] fs = d.listFiles();
        if (fs == null) return;
        String liveStem = liveStem(d, System.currentTimeMillis());
        for (File f : fs) {
            if (!f.isFile()) continue;
            String n = f.getName();
            if (n.endsWith(".mp4")) { out.add(new Clip(f, held, Kind.DONE)); continue; }
            // SHOW THE ONE BEING RECORDED. It cannot be played — no moov atom
            // until the segment closes — but hiding it made the screen claim
            // nothing was happening while the disk filled, which is worse than a
            // row that says what it is.
            if (n.endsWith(".mp4.tmp")) {
                // Only if something is actually writing it. A crash leaves a cold
                // .mp4.tmp behind, and the first version of this happily reported
                // it as GRAVANDO forever — while listing the same lost segment a
                // second time as its .h264. A stale one is skipped entirely: the
                // orphan row below is that footage, and it is the row that can
                // actually be recovered.
                if ((liveStem != null && n.equals(liveStem + ".mp4.tmp"))
                        || System.currentTimeMillis() - f.lastModified() < LIVE_MS)
                    out.add(new Clip(f, held, Kind.RECORDING));
                continue;
            }
            // A .h264 outliving its .mp4 means a segment never closed: a crash or
            // a power cut. The footage is intact and remuxable, so it gets a row
            // rather than sitting on disk unmentioned.
            if (n.endsWith(".h264")) {
                // Orphan only if nothing else represents this segment: no closed
                // .mp4, and no LIVE .mp4.tmp either. Checking just the .mp4 listed
                // the write-ahead stream of the segment being recorded right now
                // as if it were crash debris — the same one-segment-two-rows bug
                // as before, wearing a different hat.
                String stem = name(f);
                File done = new File(f.getParentFile(), stem + ".mp4");
                File tmp  = new File(f.getParentFile(), stem + ".mp4.tmp");
                boolean live = stem.equals(liveStem) || (tmp.exists()
                            && System.currentTimeMillis() - tmp.lastModified() < LIVE_MS);
                if (!done.exists() && !live) out.add(new Clip(f, held, Kind.ORPHAN));
            }
        }
    }

    public static boolean hold(Context c, Clip clip, boolean held) {
        File target = held ? keepDir(c) : dir(c);
        if (clip.mp4.getParentFile().equals(target)) return true;
        File mp4 = new File(target, clip.mp4.getName());
        // The clip moves first. If the sidecar move fails we lose telemetry, not
        // footage — the same precedence the recorder uses when it renames.
        if (!clip.mp4.renameTo(mp4)) return false;
        if (clip.vtt.exists()) FileOps.renameQuietly(clip.vtt, new File(target, clip.vtt.getName()));
        if (clip.thumb.exists()) FileOps.renameQuietly(clip.thumb, new File(target, clip.thumb.getName()));
        return true;
    }

    public static void delete(Clip clip) {
        FileOps.deleteQuietly(clip.mp4);
        if (clip.vtt.exists()) FileOps.deleteQuietly(clip.vtt);
        if (clip.thumb.exists()) FileOps.deleteQuietly(clip.thumb);
        // An orphan is one lost segment wearing three filenames. Deleting the row
        // has to take all of them, or the leftovers reappear as a ghost.
        if (clip.kind == Kind.ORPHAN) {
            File d = clip.mp4.getParentFile();
            String stem = name(clip.mp4);
            FileOps.deleteQuietly(new File(d, stem + ".mp4.tmp"));
            FileOps.deleteQuietly(new File(d, stem + ".vtt.tmp"));
        }
    }

    public static long usedBytes(Context c) {
        // The short Car Diary clips count in the budget (and are never dropped).
        return sum(dir(c)) + sum(keepDir(c)) + sum(DiaryClipTrimmer.dir(c));
    }

    public static long heldBytes(Context c) { return sum(keepDir(c)); }

    private static long sum(File d) {
        File[] fs = d.listFiles();
        long n = 0;
        if (fs != null) for (File f : fs) if (f.isFile()) n += Math.max(0, f.length());
        return n;
    }

    public static String mb(long bytes) {
        if (bytes >= 1024L * 1024 * 1024)
            return String.format(Locale.US, "%.1f GB", bytes / 1024.0 / 1024 / 1024);
        return String.format(Locale.US, "%d MB", bytes / 1024 / 1024);
    }

    public static String name(File f) {
        String n = f.getName();
        int i = n.lastIndexOf('.');
        return i < 0 ? n : n.substring(0, i);
    }

    // Length from the sidecar rather than the container: counting "-->" lines is
    // one cheap pass over ~16 KB, where asking MediaMetadataRetriever means
    // opening and parsing a 600 MB mp4 for every row in the list.
    static int cueCount(File vtt) {
        if (!vtt.exists()) return -1;
        int n = 0;
        try (BufferedReader r = new BufferedReader(new java.io.InputStreamReader(
                new java.io.FileInputStream(vtt), java.nio.charset.StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) if (line.contains(" --> ")) n++;
        } catch (java.io.IOException ignored) { return -1; }
        return n;
    }

    private static long parseStamp(String stem, long fallback) {
        int i = stem.indexOf('_');
        if (i < 0) return fallback;
        try { return STAMP.get().parse(stem.substring(i + 1)).getTime(); }
        catch (Exception e) { return fallback; }
    }
}
