package com.geely.drivemem.car;

import org.junit.Test;

import static org.junit.Assert.*;

/** The copy is taken only when the open will run onUpgrade. */
public class DbUpgradeCopyTest {
    @Test public void onlyAnOlderExistingFile() {
        assertTrue(DbUpgradeCopy.needed(41, 42));
        assertTrue(DbUpgradeCopy.needed(1, 42));
        assertFalse("same version: no upgrade", DbUpgradeCopy.needed(42, 42));
        assertFalse("new file: onCreate, nothing to keep", DbUpgradeCopy.needed(0, 42));
        assertFalse("newer file: a downgrade, not an upgrade", DbUpgradeCopy.needed(43, 42));
    }

    @Test public void deleteDbTakesTheSideFilesToo() throws Exception {
        java.io.File dir = java.nio.file.Files.createTempDirectory("dbcopy").toFile();
        java.io.File tmp = new java.io.File(dir, DbUpgradeCopy.NAME + ".tmp");
        java.io.File out = new java.io.File(dir, DbUpgradeCopy.NAME);
        for (String sfx : new String[]{"", "-journal", "-wal", "-shm"}) {
            assertTrue(new java.io.File(tmp.getPath() + sfx).createNewFile());
        }
        assertTrue(tmp.renameTo(out));
        DbUpgradeCopy.deleteDb(tmp);
        assertTrue("the copy stays", out.exists());
        assertEquals("only the copy is left", 1, dir.listFiles().length);
        out.delete();
        dir.delete();
    }
}
