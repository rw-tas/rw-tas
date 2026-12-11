package rwtas.movie;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RwtasCodecTest {

    @Test
    void minimalJsonHandlesEscapesNumbersArraysAndErrors() {
        String raw = "{\"s\":\"hello\\n\\\"world\\\"\\t\\u0041\",\"n\":-42,\"f\":3.1415927,\"b\":true,\"z\":null,\"a\":[1,false,\"x\"]}";
        Map<String, Object> obj = MinimalJson.parseObject(raw);
        assertEquals("hello\n\"world\"\tA", MinimalJson.getString(obj, "s", ""));
        assertEquals(-42, MinimalJson.getInt(obj, "n", 0));
        assertEquals(3.1415927f, MinimalJson.getFloat(obj, "f", 0.0f));
        assertTrue(MinimalJson.getBoolean(obj, "b", false));
        assertNull(obj.get("z"));
        assertEquals(3, MinimalJson.getArray(obj, "a").size());

        String encoded = MinimalJson.stringify(obj);
        Map<String, Object> reparsed = MinimalJson.parseObject(encoded);
        assertEquals(obj.get("s"), reparsed.get("s"));
        assertEquals(-42L, ((Number) reparsed.get("n")).longValue());

        assertThrows(IllegalArgumentException.class, () -> MinimalJson.parse("{broken"));
        assertThrows(IllegalArgumentException.class, () -> MinimalJson.parse("123 trailing"));

        // Exact IEEE-754 float round-trip without intermediate double-rounding
        float[] trickyFloats = new float[]{
                0.1f, 0.3f, 16.666666f, 0.060000002f, 1.4012985E-45f, 3.4028235E38f, -76.86244f, 523.3333f
        };
        for (int i = 0; i < trickyFloats.length; i++) {
            float f = trickyFloats[i];
            String enc = MinimalJson.stringify(Collections.singletonMap("v", Float.valueOf(f)));
            float dec = MinimalJson.getFloat(MinimalJson.parseObject(enc), "v", Float.NaN);
            assertEquals(Float.floatToIntBits(f), Float.floatToIntBits(dec), "Bit-exact float round-trip failed for " + f);
        }
    }

    @Test
    void jsonlRoundTripPreservesAllCommandVariantsUnitsAndExactFloats(@TempDir Path tempDir) throws Exception {
        MovieHeader header = new MovieHeader(
                1,
                "1.15",
                176,
                96,
                "maps/normal/l010;[demo]mission_1__-__Dividing_River.tmx",
                "l010;[demo]mission_1__-__Dividing_River",
                "abc123def456",
                Collections.singletonList(new MovieHeader.ModEntry("mod1", "Test Mod", "deadbeef")),
                "campaign",
                12345,
                1.0f,
                2,
                7,
                1200,
                "runner",
                "Any% test run",
                "2026-11-26T09:00:00Z");

        TasMovie movie = new TasMovie(header);
        UnitMetadata u1 = new UnitMetadata(42L, "builder#1", "builder", 0, 0, 320.125f, 480.875f);
        UnitMetadata u2 = new UnitMetadata(105L, "landFactory#1", "landFactory", 0, 50, 410.0f, 512.25f);
        movie.registerUnit(u1);
        movie.registerUnit(u2);

        TasCommand moveCmd = new TasCommand(
                5, 0, 0, null, new long[]{42L}, new String[]{"builder#1"},
                new TasWaypoint("move", null, 0, 523.3333f, 619.6667f, -1L, false, -1.0f, -1.0f, false, false, null),
                null, null, null, -1L, null, null, null,
                false, false, false, false, false, (short) 0, false, 0.0f, 0.0f, 0);

        TasCommand buildCmd = new TasCommand(
                30, 0, 0, null, new long[]{42L}, new String[]{"builder#1"},
                new TasWaypoint("build", "extractor", 2, 460.5f, 310.25f, -1L, true, 1.5f, 2.5f, true, false, "wpAct"),
                null, null, null, -1L, null, null, null,
                false, true, false, false, true, (short) 0, false, 0.0f, 0.0f, 0);

        TasCommand actionAndRally = new TasCommand(
                30, 1, 0, Integer.valueOf(0), new long[]{105L}, new String[]{"landFactory#1"},
                null, "u_tank", Float.valueOf(700.5f), Float.valueOf(800.25f), 999L,
                "aggressive", Float.valueOf(450.0f), Float.valueOf(550.0f),
                true, false, true, true, false, (short) 3, false, 0.0f, 0.0f, 0);

        movie.addCommand(moveCmd);
        movie.addCommand(buildCmd);
        movie.addCommand(actionAndRally);
        movie.putCheckpoint(600, "sha600hex");
        movie.putCheckpoint(1200, "sha1200hex");

        File out = tempDir.resolve("test.rwtas").toFile();
        RwtasCodec.writeFile(out, movie);
        assertTrue(out.isFile());

        TasMovie loaded = RwtasCodec.readFile(out);
        assertEquals(header.getMapPath(), loaded.getHeader().getMapPath());
        assertEquals(header.getMapHash(), loaded.getHeader().getMapHash());
        assertEquals(header.getInitialSeed(), loaded.getHeader().getInitialSeed());
        assertEquals(header.getAiDifficulty(), loaded.getHeader().getAiDifficulty());
        assertEquals(header.getRerecordCount(), loaded.getHeader().getRerecordCount());
        assertEquals(header.getTotalTicks(), loaded.getHeader().getTotalTicks());
        assertEquals(header.getMods(), loaded.getHeader().getMods());
        assertEquals("runner", loaded.getHeader().getAuthor());
        assertEquals("Any% test run", loaded.getHeader().getDescription());

        assertEquals(Arrays.asList(u1, u2), loaded.getAllUnitMetadata());
        assertEquals(3, loaded.getTotalCommandCount());
        assertEquals(Arrays.asList(moveCmd, buildCmd, actionAndRally), loaded.getAllCommandsSorted());
        assertEquals("sha600hex", loaded.getCheckpoints().get(Integer.valueOf(600)));
        assertEquals("sha1200hex", loaded.getCheckpoints().get(Integer.valueOf(1200)));
    }

    @Test
    void readerSupportsCommentsBlankLinesAndSingleDocumentJson() throws Exception {
        String jsonlWithComments = ""
                + "# Campaign Mission 1 TAS\n"
                + "// Comment line\n\n"
                + "{\"record\":\"header\",\"formatVersion\":1,\"mapPath\":\"maps/m1.tmx\",\"initialSeed\":77,\"rerecordCount\":2,\"totalTicks\":100}\n"
                + "{\"record\":\"cmd\",\"tick\":10,\"team\":0,\"units\":[7],\"wp\":{\"type\":\"move\",\"x\":100.0,\"y\":200.0}}\n";

        TasMovie m1 = RwtasCodec.readFromString(jsonlWithComments);
        assertEquals(77, m1.getHeader().getInitialSeed());
        assertEquals(2, m1.getHeader().getRerecordCount());
        assertEquals(1, m1.getTotalCommandCount());
        assertEquals("move", m1.getCommandsAtTick(10).get(0).waypoint.type);

        String singleDoc = "{\n"
                + "  \"header\": {\"mapPath\": \"maps/m1.tmx\", \"initialSeed\": 99, \"totalTicks\": 50},\n"
                + "  \"units\": [{\"id\": 7, \"tag\": \"builder#1\", \"type\": \"builder\", \"team\": 0, \"tick\": 0, \"x\": 10.0, \"y\": 20.0}],\n"
                + "  \"commands\": [{\"tick\": 12, \"team\": 0, \"units\": [7], \"stop\": true}]\n"
                + "}";

        TasMovie m2 = RwtasCodec.readFromString(singleDoc);
        assertEquals(99, m2.getHeader().getInitialSeed());
        assertEquals(1, m2.getAllUnitMetadata().size());
        List<TasCommand> t12 = m2.getCommandsAtTick(12);
        assertEquals(1, t12.size());
        assertTrue(t12.get(0).stop);
    }
}
