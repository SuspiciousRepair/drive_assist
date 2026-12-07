package com.geely.drivemem.util;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Merges the trip history of a backup into the live car.db.
 *
 * The backup is ATTACHed as schema "old". Its rows keep their own ids. The
 * live rows move up past them, so ids still follow time, and every reference
 * to a moved row moves with it. Only columns present in both are copied: a
 * column the backup lacks stays NULL or takes its default. daily_stat is keyed
 * by date, and the live day wins on a clash.
 *
 * The backup must already be on the live schema version (the caller runs the
 * app's own migrations on it first), so "common columns" only ever covers
 * column ORDER differences between a migrated and a freshly created table.
 *
 * Plain SQL through {@link Sql}, so the same code runs on the car and in the
 * JVM unit tests (sqlite-jdbc).
 */
public final class DbMerge {
    private DbMerge() {}

    /** The few SQL calls the merge needs. Arguments are bound, never spliced. */
    public interface Sql {
        void exec(String sql, Object... args) throws Exception;
        long queryLong(String sql, Object... args) throws Exception;
        /** Column names of schema.table, empty when the table is missing. */
        List<String> columns(String schema, String table) throws Exception;
    }

    static final String[] ID_TABLES = {
        "telemetry_sample", "trip", "charge_session", "park_session",
        "comfort_event", "battery_health_reading", "charge_stop_event",
        "valet_session", "trip_energy_segment", "trip_point",
        "diary_event", "aux_12v_reading", "toll_booth", "toll_passage",
        "parking_cost", "trip_edit", "sensor_event"};

    /** column -> table it points at, per table. */
    static final Map<String, Map<String, String>> REFS = new LinkedHashMap<>();
    static {
        for (String t : new String[]{"trip", "charge_session", "park_session"}) {
            Map<String, String> m = new LinkedHashMap<>();
            m.put("start_sample_id", "telemetry_sample");
            m.put("end_sample_id", "telemetry_sample");
            REFS.put(t, m);
        }
        Map<String, String> seg = new LinkedHashMap<>();
        seg.put("trip_id", "trip");
        REFS.put("trip_energy_segment", seg);
        Map<String, String> points = new LinkedHashMap<>();
        points.put("trip_id", "trip");
        REFS.put("trip_point", points);
        Map<String, String> stop = new LinkedHashMap<>();
        stop.put("session_id", "charge_session");
        REFS.put("charge_stop_event", stop);
        Map<String, String> diary = new LinkedHashMap<>();
        diary.put("parent_id", "diary_event");
        REFS.put("diary_event", diary);
        Map<String, String> toll = new LinkedHashMap<>();
        toll.put("trip_id", "trip");
        toll.put("booth_id", "toll_booth");
        REFS.put("toll_passage", toll);
        Map<String, String> parking = new LinkedHashMap<>();
        parking.put("valet_id", "valet_session");
        REFS.put("parking_cost", parking);
        Map<String, String> edit = new LinkedHashMap<>();
        edit.put("trip_id", "trip");
        REFS.put("trip_edit", edit);
        Map<String, String> sensor = new LinkedHashMap<>();
        sensor.put("diary_entry_id", "diary_event");
        REFS.put("sensor_event", sensor);
    }

    /** What happened, per table. offsets: how far each table's live ids moved,
     * which the caller also applies to ids it keeps outside the database. */
    public static final class Result {
        public final Map<String, Long> offsets = new LinkedHashMap<>();
        public final Map<String, Long> added = new LinkedHashMap<>();
    }

    /** True when the backup's history reaches into the live one: the same
     * trips are already here (a restore pressed twice, or a backup of this
     * very database). Merging then would double them, so the caller skips
     * the trips. A wiped car has only rows newer than its backup. */
    public static boolean overlaps(Sql db) throws Exception {
        for (String[] tc : new String[][]{{"telemetry_sample", "ts_ms"}, {"trip", "start_ms"}}) {
            if (db.columns("main", tc[0]).isEmpty() || db.columns("old", tc[0]).isEmpty()) continue;
            if (db.queryLong("SELECT COUNT(*) FROM main." + tc[0]) == 0) continue;
            if (db.queryLong("SELECT COUNT(*) FROM old." + tc[0]) == 0) continue;
            long liveFirst = db.queryLong("SELECT MIN(" + tc[1] + ") FROM main." + tc[0]);
            long oldLast = db.queryLong("SELECT MAX(" + tc[1] + ") FROM old." + tc[0]);
            if (liveFirst <= oldLast) return true;
        }
        return false;
    }

    /** Runs inside the caller's transaction. Throws on any count mismatch, so
     * the caller's rollback leaves the live database untouched. */
    public static Result merge(Sql db) throws Exception {
        Result r = new Result();
        List<String> tables = new ArrayList<>();
        for (String t : ID_TABLES) {
            if (!db.columns("main", t).isEmpty() && !db.columns("old", t).isEmpty()) tables.add(t);
        }
        Map<String, Long> before = new LinkedHashMap<>();
        for (String t : tables) {
            r.offsets.put(t, db.queryLong("SELECT COALESCE(MAX(id),0) FROM old." + t));
            before.put(t, db.queryLong("SELECT COUNT(*) FROM main." + t));
            r.added.put(t, db.queryLong("SELECT COUNT(*) FROM old." + t));
        }

        // 1. Move live rows up past the backup's ids. Two steps (negate, then
        //    flip back) so a moved id never clashes with one not yet moved.
        for (String t : tables) {
            long off = r.offsets.get(t);
            if (off == 0) continue;
            db.exec("UPDATE main." + t + " SET id = -(id + ?)", off);
            db.exec("UPDATE main." + t + " SET id = -id");
        }
        // 2. Live references follow the rows they point at, also in a live
        //    table the backup does not have (a backup older than trip_edit:
        //    its rows stay, but their trip ids moved with the trips).
        for (Map.Entry<String, Map<String, String>> e : REFS.entrySet()) {
            String t = e.getKey();
            List<String> here = db.columns("main", t);
            if (here.isEmpty()) continue;
            for (Map.Entry<String, String> ref : e.getValue().entrySet()) {
                Long off = r.offsets.get(ref.getValue());
                if (!here.contains(ref.getKey()) || off == null || off == 0) continue;
                db.exec("UPDATE main." + t + " SET " + ref.getKey() + " = " + ref.getKey()
                    + " + ? WHERE " + ref.getKey() + " IS NOT NULL", off);
            }
        }
        // 3. The backup's rows go in with their ids unchanged.
        Map<String, Long> skipped = new LinkedHashMap<>();
        for (String t : tables) {
            String cl = commonColumns(db, t);
            if ("diary_event".equals(t) && db.columns("main", t).contains("uuid")
                    && db.columns("old", t).contains("uuid")) {
                mergeDiary(db, cl, r, skipped);
                continue;
            }
            if (("toll_booth".equals(t) || "toll_passage".equals(t) || "parking_cost".equals(t)
                    || "sensor_event".equals(t))
                    && db.columns("main", t).contains("uuid")
                    && db.columns("old", t).contains("uuid")) {
                mergeUniqueUuid(db, t, cl, r, skipped);
                continue;
            }
            if (("trip".equals(t) || "charge_session".equals(t) || "valet_session".equals(t)
                    || "trip_edit".equals(t) || "battery_health_reading".equals(t)
                    || "aux_12v_reading".equals(t))
                    && db.columns("main", t).contains("uid")
                    && db.columns("old", t).contains("uid")) {
                mergeUniqueUuid(db, t, cl, r, skipped);
                continue;
            }
            db.exec("INSERT INTO main." + t + " (" + cl + ") SELECT " + cl + " FROM old." + t);
        }
        // 3b. Child rows imported from the backup whose parent was skipped as a duplicate
        //     must repoint from old.<parent>.id to the surviving main.<parent>.id.
        remapChildRefsForDuplicates(db, tables, "trip_energy_segment", "trip_id", "trip", "uid", r, skipped);
        remapChildRefsForDuplicates(db, tables, "trip_point", "trip_id", "trip", "uid", r, skipped);
        remapChildRefsForDuplicates(db, tables, "trip_edit", "trip_id", "trip", "uid", r, skipped);
        remapChildRefsForDuplicates(db, tables, "toll_passage", "trip_id", "trip", "uid", r, skipped);
        remapChildRefsForDuplicates(db, tables, "charge_stop_event", "session_id", "charge_session", "uid", r, skipped);
        remapChildRefsForDuplicates(db, tables, "parking_cost", "valet_id", "valet_session", "uid", r, skipped);
        remapChildRefsForDuplicates(db, tables, "toll_passage", "booth_id", "toll_booth", "uuid", r, skipped);
        remapChildRefsForDuplicates(db, tables, "sensor_event", "diary_entry_id", "diary_event", "uuid", r, skipped);
        if (!db.columns("main", "daily_stat").isEmpty() && !db.columns("old", "daily_stat").isEmpty()) {
            String cl = commonColumns(db, "daily_stat");
            db.exec("INSERT OR IGNORE INTO main.daily_stat (" + cl + ") SELECT " + cl + " FROM old.daily_stat");
        }
        if (!db.columns("main", "domain_config").isEmpty()
                && !db.columns("old", "domain_config").isEmpty()) {
            String cl = commonColumns(db, "domain_config");
            db.exec("INSERT OR IGNORE INTO main.domain_config (" + cl
                + ") SELECT " + cl + " FROM old.domain_config");
        }
        // 4. AUTOINCREMENT must hand out ids above everything now present.
        for (String t : tables) {
            long mx = db.queryLong("SELECT COALESCE(MAX(id),0) FROM main." + t);
            if (db.queryLong("SELECT COUNT(*) FROM main.sqlite_sequence WHERE name = ?", t) > 0) {
                db.exec("UPDATE main.sqlite_sequence SET seq = ? WHERE name = ?", mx, t);
            } else {
                db.exec("INSERT INTO main.sqlite_sequence(name, seq) VALUES (?, ?)", t, mx);
            }
        }
        for (String t : tables) {
            long after = db.queryLong("SELECT COUNT(*) FROM main." + t);
            if (after != before.get(t) + r.added.get(t)) {
                throw new IllegalStateException(t + ": " + before.get(t) + " live + "
                    + r.added.get(t) + " backup != " + after + " merged");
            }
        }
        return r;
    }

    /** diary_event has UNIQUE(uuid). An entry that is on both sides (a backup
     * restored onto a car that still has it) stays once, as the live row, and
     * the backup's follow-up rows that point at it move to the live row. */
    private static void mergeDiary(Sql db, String cl, Result r, Map<String, Long> skipped) throws Exception {
        long off = r.offsets.get("diary_event");
        String liveUuids = "(SELECT uuid FROM main.diary_event WHERE id > ? AND uuid IS NOT NULL)";
        long dup = db.queryLong("SELECT COUNT(*) FROM old.diary_event WHERE uuid IN " + liveUuids, off);
        db.exec("INSERT INTO main.diary_event (" + cl + ") SELECT " + cl
            + " FROM old.diary_event WHERE uuid IS NULL OR uuid NOT IN "
            + "(SELECT uuid FROM main.diary_event WHERE uuid IS NOT NULL)");
        if (dup == 0) return;
        skipped.put("diary_event", dup);
        r.added.put("diary_event", r.added.get("diary_event") - dup);
        if (!db.columns("main", "diary_event").contains("parent_id")
                || !db.columns("old", "diary_event").contains("parent_id")) return;
        db.exec("UPDATE main.diary_event SET parent_id = (SELECT m.id FROM old.diary_event o "
            + "JOIN main.diary_event m ON m.uuid = o.uuid AND m.id > ? "
            + "WHERE o.id = main.diary_event.parent_id) "
            + "WHERE id <= ? AND parent_id IN (SELECT o.id FROM old.diary_event o WHERE o.uuid IN "
            + liveUuids + ")", off, off, off);
    }

    /** Tables with UNIQUE(uuid)/UNIQUE(uid): keep the live row on conflict so user edits
     * survive restores, and track how many backup rows were skipped for FK remapping. */
    private static void mergeUniqueUuid(Sql db, String table, String cl, Result r,
                                        Map<String, Long> skipped) throws Exception {
        long beforeCount = db.queryLong("SELECT COUNT(*) FROM main." + table);
        db.exec("INSERT OR IGNORE INTO main." + table + " (" + cl + ") SELECT " + cl + " FROM old." + table);
        long afterCount = db.queryLong("SELECT COUNT(*) FROM main." + table);
        long inserted = afterCount - beforeCount;
        long dup = r.added.get(table) - inserted;
        if (dup > 0) {
            skipped.put(table, dup);
        }
        r.added.put(table, inserted);
    }

    private static void remapChildRefsForDuplicates(
            Sql db, List<String> tables, String child, String fkCol, String parent,
            String uidCol, Result r, Map<String, Long> skipped) throws Exception {
        Long dupCount = skipped.get(parent);
        if (dupCount == null || dupCount <= 0) {
            return;
        }
        if (!tables.contains(child) || !tables.contains(parent)) {
            return;
        }
        Long childOff = r.offsets.get(child);
        Long parentOff = r.offsets.get(parent);
        if (childOff == null || childOff <= 0 || parentOff == null || parentOff <= 0) {
            return;
        }
        if (!db.columns("main", parent).contains(uidCol)
                || !db.columns("old", parent).contains(uidCol)
                || !db.columns("main", child).contains(fkCol)) {
            return;
        }
        db.exec("UPDATE main." + child + " SET " + fkCol + " = ("
            + "SELECT m.id FROM old." + parent + " o "
            + "JOIN main." + parent + " m ON m." + uidCol + " = o." + uidCol + " AND m.id > ? "
            + "WHERE o.id = main." + child + "." + fkCol + ") "
            + "WHERE id <= ? AND " + fkCol + " IN ("
            + "SELECT o.id FROM old." + parent + " o WHERE o." + uidCol + " IN ("
            + "SELECT " + uidCol + " FROM main." + parent + " WHERE id > ? AND " + uidCol + " IS NOT NULL))",
            parentOff, childOff, parentOff);
    }

    private static String commonColumns(Sql db, String t) throws Exception {
        List<String> main = db.columns("main", t);
        StringBuilder sb = new StringBuilder();
        for (String c : db.columns("old", t)) {
            if (!main.contains(c)) continue;
            if (sb.length() > 0) sb.append(", ");
            sb.append('"').append(c).append('"');
        }
        return sb.toString();
    }
}
