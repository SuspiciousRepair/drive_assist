package com.geely.drivemem.sensors;

import org.junit.Test;

import java.io.IOException;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class OverpassWaysTest {

    private static final class Way {
        final Map<String, String> tags; final double[] lat, lon;
        Way(Map<String, String> t, double[] la, double[] lo) { tags = t; lat = la; lon = lo; }
    }

    private static List<Way> read(String json) throws IOException {
        List<Way> out = new ArrayList<>();
        OverpassWays.read(new StringReader(json), (t, la, lo) -> out.add(new Way(t, la, lo)));
        return out;
    }

    /** Shaped like a real Overpass {@code out tags geom} answer. */
    private static final String ANSWER = "{\n"
        + "  \"version\": 0.6,\n"
        + "  \"generator\": \"Overpass API 0.7.62\",\n"
        + "  \"osm3s\": {\"timestamp_osm_base\": \"2026-12-02T19:09:53Z\", \"copyright\": \"ODbL\"},\n"
        + "  \"elements\": [\n"
        + "    {\"type\": \"node\", \"id\": 1, \"lat\": -23.5, \"lon\": -46.5, \"tags\": {\"maxspeed\": \"10\"}},\n"
        + "    {\n"
        + "      \"type\": \"way\",\n"
        + "      \"id\": 42,\n"
        + "      \"bounds\": {\"minlat\": -23.6, \"minlon\": -46.6, \"maxlat\": -23.5, \"maxlon\": -46.5},\n"
        + "      \"geometry\": [\n"
        + "        null,\n"
        + "        { \"lat\": -23.6000000, \"lon\": -46.6000000 },\n"
        + "        { \"lat\": -2.359e1, \"lon\": -46.6 }\n"
        + "      ],\n"
        + "      \"tags\": {\n"
        + "        \"highway\": \"motorway\",\n"
        + "        \"maxspeed\": \"120\",\n"
        + "        \"name\": \"Rodovia \\\"Ayrton\\\" S\\u00e3o\\/Paulo\",\n"
        + "        \"lanes\": \"3\"\n"
        + "      }\n"
        + "    },\n"
        + "    {\"type\": \"way\", \"id\": 43, \"nodes\": [1, 2, [3]], \"geometry\": [], \"tags\": {}}\n"
        + "  ]\n"
        + "}\n";

    @Test public void readsWaysAndSkipsEverythingElse() throws IOException {
        List<Way> ways = read(ANSWER);
        assertEquals(2, ways.size());
        Way w = ways.get(0);
        assertEquals("motorway", w.tags.get("highway"));
        assertEquals("120", w.tags.get("maxspeed"));
        assertEquals("Rodovia \"Ayrton\" São/Paulo", w.tags.get("name"));
        assertEquals(3, w.lat.length);
        assertTrue(Double.isNaN(w.lat[0]));
        assertEquals(-23.6, w.lat[1], 1e-9);
        assertEquals(-23.59, w.lat[2], 1e-9);
        assertEquals(-46.6, w.lon[2], 1e-9);
        assertEquals(0, ways.get(1).lat.length);
    }

    @Test public void countsOnlyWays() throws IOException {
        assertEquals(2, OverpassWays.read(new StringReader(ANSWER), (t, la, lo) -> { }));
    }

    @Test public void emptyAnswers() throws IOException {
        assertEquals(0, read("{}").size());
        assertEquals(0, read("{\"elements\": []}").size());
    }

    @Test public void longGeometryGrows() throws IOException {
        StringBuilder sb = new StringBuilder("{\"elements\":[{\"type\":\"way\",\"geometry\":[");
        for (int i = 0; i < 500; i++) {
            if (i > 0) sb.append(',');
            sb.append("{\"lat\":").append(-23 - i * 0.001).append(",\"lon\":-46}");
        }
        sb.append("],\"tags\":{\"maxspeed\":\"50\"}}]}");
        List<Way> ways = read(sb.toString());
        assertEquals(500, ways.get(0).lat.length);
        assertEquals(-23.499, ways.get(0).lat[499], 1e-9);
    }

    @Test public void serverErrorRemarkThrows() {
        String cut = "{\"elements\":[{\"type\":\"way\",\"geometry\":[],\"tags\":{}}],"
            + "\"remark\":\"runtime error: Query timed out in \\\"query\\\" at line 1 after 121 seconds.\"}";
        try {
            read(cut);
            fail();
        } catch (IOException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("timed out"));
        }
    }

    @Test public void harmlessRemarkIsAccepted() throws IOException {
        assertEquals(0, read("{\"elements\":[],\"remark\":\"no data\"}").size());
    }

    @Test public void brokenJsonThrows() {
        try {
            read("{\"elements\":[{\"type\":\"way\",\"geometry\":[{\"lat\":1");
            fail();
        } catch (IOException expected) {
            // ok
        }
    }

    @Test public void wayEndToEndIntoTheIndex() throws IOException {
        SpeedLimitIndex.Builder b = new SpeedLimitIndex.Builder();
        OverpassWays.read(new StringReader(ANSWER), b);
        SpeedLimitIndex idx = b.build();
        assertEquals(1, idx.wayCount());
        assertEquals(120, idx.limitAt(-23.595, -46.60004, 0));
    }
}
