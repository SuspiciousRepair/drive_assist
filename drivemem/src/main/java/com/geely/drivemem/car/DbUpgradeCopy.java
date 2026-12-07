package com.geely.drivemem.car;

import android.content.Context;
import android.database.sqlite.SQLiteDatabase;
import android.util.Log;

import com.geely.drivemem.util.AppBackup;

import java.io.File;

/** A copy of car.db taken just before CarDb's onUpgrade changes it.
 *
 * onUpgrade runs in one transaction, so a migration that throws leaves the
 * old database as it was. This copy is for the other case: a migration that
 * finishes but writes something wrong. It sits next to car.db in the app's
 * own databases/ folder, one file, the newest upgrade only. To go back, stop
 * the app and put it in place of car.db (deleting car.db-wal and -shm).
 *
 * A failed copy is logged and the upgrade goes on: the daily backup
 * (AppBackup) still exists, and the app cannot work without its database. */
public final class DbUpgradeCopy {
    static final String TAG = CarAccess.TAG;
    public static final String NAME = "car-before-upgrade.db";

    private DbUpgradeCopy() {}

    /** True when opening a database at {@code fileVersion} runs onUpgrade to
     * {@code appVersion}. 0 is a new file (onCreate): nothing to keep. A newer
     * file is a downgrade, which onUpgrade does not run. Pure. */
    static boolean needed(int fileVersion, int appVersion) {
        return fileVersion > 0 && fileVersion < appVersion;
    }

    /** Copies {@code dbName} before its first open when that open will upgrade it. */
    static void ifNeeded(Context ctx, String dbName, int appVersion) {
        File live = ctx.getDatabasePath(dbName);
        if (!live.exists()) return;
        int fileVersion;
        try {
            SQLiteDatabase ro = SQLiteDatabase.openDatabase(live.getPath(), null,
                SQLiteDatabase.OPEN_READONLY);
            try { fileVersion = ro.getVersion(); } finally { ro.close(); }
        } catch (Throwable t) {
            Log.w(TAG, "db upgrade copy: cannot read version: " + t);
            return;
        }
        if (!needed(fileVersion, appVersion)) return;
        File out = ctx.getDatabasePath(NAME);
        File tmp = ctx.getDatabasePath(NAME + ".tmp");
        try {
            long t0 = System.currentTimeMillis();
            AppBackup.snapshotDb(ctx, tmp);
            deleteDb(out);
            if (!tmp.renameTo(out)) throw new java.io.IOException("rename failed");
            // The rename moves only the main file: the copy's empty journal
            // still carries the tmp name.
            deleteDb(tmp);
            Log.i(TAG, "db upgrade copy: v" + fileVersion + " -> v" + appVersion + ", "
                + out.length() + " bytes in " + (System.currentTimeMillis() - t0) + " ms");
        } catch (Throwable t) {
            deleteDb(tmp);
            // An older copy would now pass for the one before THIS upgrade.
            deleteDb(out);
            Log.w(TAG, "db upgrade copy: failed, upgrade goes on: " + t);
        }
    }

    /** Deletes a database file and its -wal, -shm and -journal files. */
    static void deleteDb(File f) {
        for (String sfx : new String[]{"", "-wal", "-shm", "-journal"}) {
            com.geely.drivemem.util.FileOps.deleteQuietly(new File(f.getPath() + sfx));
        }
    }
}
