package com.geely.drivemem.util;

import android.util.Log;

import com.geely.drivemem.car.CarAccess;

import java.io.File;

/** Small checked wrappers for best-effort {@link File} operations so callers
 * never silently drop boolean return values from {@code delete}, {@code mkdirs},
 * {@code renameTo}, {@code setLastModified}, or permission changes. */
public final class FileOps {
    private FileOps() {}

    /** Best-effort delete; logs if an existing file could not be removed. */
    public static boolean deleteQuietly(File f) {
        if (f == null || !f.exists()) return true;
        boolean ok = f.delete();
        if (!ok && f.exists()) {
            Log.w(CarAccess.TAG, "file: could not delete " + f.getName());
        }
        return ok;
    }

    /** Ensures directory exists; logs if creation fails. */
    public static boolean ensureDir(File d) {
        if (d == null) return false;
        if (d.isDirectory()) return true;
        boolean ok = d.mkdirs() || d.isDirectory();
        if (!ok) {
            Log.w(CarAccess.TAG, "file: could not create dir " + d.getName());
        }
        return ok;
    }

    /** Best-effort rename; logs if it failed. */
    public static boolean renameQuietly(File src, File dst) {
        if (src == null || dst == null) return false;
        boolean ok = src.renameTo(dst);
        if (!ok) {
            Log.w(CarAccess.TAG, "file: could not rename " + src.getName() + " -> " + dst.getName());
        }
        return ok;
    }

    /** Best-effort mtime touch for LRU caches. */
    public static void touchQuietly(File f, long ms) {
        if (f == null) return;
        if (!f.setLastModified(ms) && f.exists()) {
            Log.w(CarAccess.TAG, "file: could not touch " + f.getName());
        }
    }

    /** Restricts a sensitive file (e.g. client cert / PKCS#12) to owner-only (0600). */
    public static void restrictOwnerOnly(File f) {
        if (f == null) return;
        boolean ok = f.setReadable(false, false)
            & f.setWritable(false, false)
            & f.setReadable(true, true)
            & f.setWritable(true, true);
        if (!ok) {
            Log.w(CarAccess.TAG, "file: could not tighten permissions on " + f.getName());
        }
    }
}
