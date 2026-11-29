package com.geely.drivemem.state;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class ChargeCurveCodecTest {

    @Test
    public void nullAndEmptyInputsReturnNullOrEmpty() {
        assertNull(ChargeCurveCodec.encode(1000L, null, 10));
        assertNull(ChargeCurveCodec.encode(1000L, Collections.emptyList(), 10));
        assertTrue(ChargeCurveCodec.decode(null).isEmpty());
        assertTrue(ChargeCurveCodec.decode("").isEmpty());
        assertTrue(ChargeCurveCodec.decode("not-json").isEmpty());
    }

    @Test
    public void encodeProducesDriveSyncShapeAndRoundTripsViaDecode() throws Exception {
        List<ChargeCurveCodec.SamplePoint> pts = Arrays.asList(
            new ChargeCurveCodec.SamplePoint(0, 6.42, 220.0, 29.18, 25, 24.5, 22.0),
            new ChargeCurveCodec.SamplePoint(300, null, null, null, 45, null, 22.5),
            new ChargeCurveCodec.SamplePoint(900, 7.1, 221.3, 32.08, 80, 27.0, null)
        );
        String json = ChargeCurveCodec.encode(1_700_000_000_000L, pts, 240);
        assertNotNull(json);

        JSONObject root = new JSONObject(json);
        assertEquals(1_700_000_000_000L, root.getLong("t0_ms"));
        JSONArray cols = root.getJSONArray("columns");
        assertEquals(7, cols.length());
        assertEquals("dt_s", cols.getString(0));
        assertEquals("soc_pct", cols.getString(4));

        List<ChargeCurveCodec.SamplePoint> decoded = ChargeCurveCodec.decode(json);
        assertEquals(3, decoded.size());
        assertEquals(0, decoded.get(0).dtSeconds);
        assertEquals(6.42, decoded.get(0).powerKw, 0.001);
        assertEquals(Integer.valueOf(25), decoded.get(0).socPct);

        assertEquals(300, decoded.get(1).dtSeconds);
        assertNull(decoded.get(1).powerKw);
        assertEquals(Integer.valueOf(45), decoded.get(1).socPct);

        assertEquals(900, decoded.get(2).dtSeconds);
        assertNull(decoded.get(2).outTempC);
        assertEquals(Integer.valueOf(80), decoded.get(2).socPct);
    }

    @Test
    public void downsamplingPreservesEndpointsAndRespectsMaxPoints() {
        List<ChargeCurveCodec.SamplePoint> many = new ArrayList<>();
        for (int i = 0; i <= 100; i++) {
            many.add(new ChargeCurveCodec.SamplePoint(i * 10, 6.5, 220.0, 29.5, i, 25.0, 20.0));
        }
        String json = ChargeCurveCodec.encode(5000L, many, 12);
        List<ChargeCurveCodec.SamplePoint> decoded = ChargeCurveCodec.decode(json);
        assertEquals(12, decoded.size());
        assertEquals(0, decoded.get(0).dtSeconds);
        assertEquals(1000, decoded.get(decoded.size() - 1).dtSeconds);
        assertEquals(Integer.valueOf(0), decoded.get(0).socPct);
        assertEquals(Integer.valueOf(100), decoded.get(decoded.size() - 1).socPct);
    }
}
