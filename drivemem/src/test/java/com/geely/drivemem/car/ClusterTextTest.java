package com.geely.drivemem.car;

import org.junit.Test;
import static org.junit.Assert.*;

/** The cluster song message, against messages the car's media app sent
 * (logcat CmdSmdManager composeMcuData, prop 0x2170a047, 2026-12-02). */
public class ClusterTextTest {
    private static final String BREAK =
        "01 90 00 07 90 42 00 72 00 65 00 10 61 00 6b 00 20 00 69 20 00 6e 00 20 00 74 00 30 68 00 65 00 20 00 47 40 00 6c 00 61 00 73 00 50 73 00 de 00 00 00 00 07 92 54 00 68 00 65 00 10 20 00 4d 00 6f 00 76 20 00 65 00 6d 00 65 00 30 6e 00 74 00 2c 00 20 40 00 43 00 68 00 61 00 50 6c 00 d9 00 00 00 00 07 8c 57 00 61 00 79 00 10 73 00 20 00 4f 00 66 20 00 20 00 54 00 68 00 30 65 00 20 00 57 00 6f 40 00 72 00 6c 00 64 00 50 65 00 00 00 00 00 00";
    private static final String IRIS_08 =
        "01 90 00 08 20 49 00 72 00 69 00 10 73 00 cf 00 00 00 00 08 fa 54 00 68 00 65 00 10 20 00 47 00 6f 00 6f 20 00 20 00 47 00 6f 00 30 6f 00 20 00 44 00 6f 40 00 6c 00 6c 00 73 00 50 20 00 22 20 20 00 56 60 00 ed 00 64 00 65 00 70 6f 00 20 00 64 00 69 80 00 73 00 70 00 6f 00 90 d7 00 00 00 00 00 00 08 8c 44 00 69 00 7a 00 10 7a 00 79 00 20 00 75 20 00 70 00 20 00 74 00 30 68 00 65 00 20 00 47 40 00 69 00 72 00 6c 00 50 b2 00 00 00 00 00 00";

    private static String hex(byte[] b) {
        StringBuilder s = new StringBuilder();
        for (byte x : b) { if (s.length() > 0) s.append(' '); s.append(String.format("%02x", x & 0xff)); }
        return s.toString();
    }

    @Test public void rebuildsTheCarsMessageByteForByte() {
        assertEquals(BREAK, hex(ClusterText.mediaMessage("Break in the Glass", "The Movement, Chal", "Ways Of The World")));
    }

    @Test public void rebuildsAMessageWithAccentsAndAFullLine() {
        // 31 characters: the longest line; the bullet and the accent are UTF-16.
        assertEquals(IRIS_08, hex(ClusterText.mediaMessage(0x08, "Iris", "The Goo Goo Dolls • Vídeo dispo", "Dizzy up the Girl")));
    }

    @Test public void lengthIsTheRealPayloadNotAFixedSize() {
        // Zero padding to 147 bytes made the cluster show "unknown" (car, 2026-12-02).
        byte[] m = ClusterText.mediaMessage("60 km/h", " ", " ");
        assertEquals(m.length - 3, (m[1] & 0xff) | (m[2] & 0xff) << 8);
        assertEquals(0, (m.length - 3) % 8);
    }

    @Test public void longTextIsCutAt31Characters() {
        byte[] a = ClusterText.mediaMessage("1234567890123456789012345678901XYZ", " ", " ");
        byte[] b = ClusterText.mediaMessage("1234567890123456789012345678901", " ", " ");
        assertArrayEquals(b, a);
    }

    @Test public void limitShowsOnlyOutOfParkWithTheSwitchOn() {
        assertEquals("60 km/h", ClusterText.wanted(true, false, 60, "%1$d km/h"));
        assertNull(ClusterText.wanted(true, true, 60, "%1$d km/h"));
        assertNull(ClusterText.wanted(false, false, 60, "%1$d km/h"));
        assertNull(ClusterText.wanted(true, false, null, "%1$d km/h"));
        assertNull(ClusterText.wanted(true, false, 0, "%1$d km/h"));
    }

    @Test public void singerLineIsTheRoadNameOrASpace() {
        assertEquals("Bandeirantes", ClusterText.singerLine(" Rodovia dos Bandeirantes "));
        assertEquals(" ", ClusterText.singerLine(null));
        assertEquals(" ", ClusterText.singerLine(""));
    }

    @Test public void kindOfRoadIsDropped() {
        assertEquals("Consolação", ClusterText.shortName("Rua da Consolação"));
        assertEquals("Santos", ClusterText.shortName("Alameda Santos"));
        assertEquals("Paulista", ClusterText.shortName("Av. Paulista"));
        assertEquals("23 de Maio", ClusterText.shortName("Avenida 23 de Maio"));
        assertEquals("Pinheiros", ClusterText.shortName("Marginal Pinheiros"));
        // Nothing left after the kind: the name stays whole.
        assertEquals("Rua", ClusterText.shortName("Rua"));
        assertEquals("Rua da", ClusterText.shortName("Rua da"));
        // A number, or a name that is not a kind, stays.
        assertEquals("SP-348", ClusterText.shortName("SP-348"));
        assertEquals("Ruas Novas", ClusterText.shortName("Ruas Novas"));
    }
}
