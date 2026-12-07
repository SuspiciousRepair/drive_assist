package com.geely.drivemem.util;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.attribute.PosixFilePermission;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** Unit tests for {@link FileOps}. */
public class FileOpsTest {
    @Rule public final TemporaryFolder tmp = new TemporaryFolder();

    @Test public void ensureDirCreatesNestedDirectories() {
        File nested = new File(tmp.getRoot(), "a/b/c");
        assertFalse(nested.exists());
        assertTrue(FileOps.ensureDir(nested));
        assertTrue(nested.isDirectory());
        assertTrue(FileOps.ensureDir(nested));
        assertFalse(FileOps.ensureDir(null));
    }

    @Test public void deleteQuietlyRemovesExistingAndIgnoresMissing() throws Exception {
        File f = tmp.newFile("sample.txt");
        assertTrue(f.exists());
        assertTrue(FileOps.deleteQuietly(f));
        assertFalse(f.exists());
        assertTrue(FileOps.deleteQuietly(f));
        assertTrue(FileOps.deleteQuietly(null));
    }

    @Test public void renameQuietlyMovesFile() throws Exception {
        File src = tmp.newFile("before.txt");
        File dst = new File(tmp.getRoot(), "after.txt");
        assertTrue(FileOps.renameQuietly(src, dst));
        assertFalse(src.exists());
        assertTrue(dst.exists());
        assertFalse(FileOps.renameQuietly(null, dst));
        assertFalse(FileOps.renameQuietly(dst, null));
    }

    @Test public void touchQuietlyUpdatesModificationTime() throws Exception {
        File f = tmp.newFile("touch.txt");
        long target = 1_700_000_000_000L;
        FileOps.touchQuietly(f, target);
        assertEquals(target, f.lastModified());
        FileOps.touchQuietly(null, target);
    }

    @Test public void restrictOwnerOnlyClearsGroupAndWorldPermissions() throws Exception {
        File secret = tmp.newFile("client.p12");
        try (FileOutputStream fos = new FileOutputStream(secret)) {
            fos.write("cert".getBytes(StandardCharsets.UTF_8));
        }
        assertTrue(secret.setReadable(true, false));
        assertTrue(secret.setWritable(true, false));

        FileOps.restrictOwnerOnly(secret);

        Set<PosixFilePermission> perms = Files.getPosixFilePermissions(secret.toPath());
        assertTrue(perms.contains(PosixFilePermission.OWNER_READ));
        assertTrue(perms.contains(PosixFilePermission.OWNER_WRITE));
        assertFalse(perms.contains(PosixFilePermission.GROUP_READ));
        assertFalse(perms.contains(PosixFilePermission.GROUP_WRITE));
        assertFalse(perms.contains(PosixFilePermission.OTHERS_READ));
        assertFalse(perms.contains(PosixFilePermission.OTHERS_WRITE));
    }
}
