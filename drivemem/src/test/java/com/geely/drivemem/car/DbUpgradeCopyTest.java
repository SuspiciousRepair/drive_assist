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
}
