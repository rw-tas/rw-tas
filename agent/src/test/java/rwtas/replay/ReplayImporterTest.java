package rwtas.replay;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import rwtas.bridge.EngineBridge;
import rwtas.movie.RwtasCodec;
import rwtas.movie.TasCommand;
import rwtas.movie.TasMovie;
import rwtas.movie.TasWaypoint;

import java.io.File;
import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReplayImporterTest {

    private static final File STEAM_RW_DIR = new File("C:\\Program Files (x86)\\Steam\\steamapps\\common\\Rusted Warfare");
    private static final File GAME_LIB_JAR = new File(STEAM_RW_DIR, "game-lib.jar");

    @Test
    void importBuildsCleanEditableMovieSavesRwtasAndRefusesSteamWrites(@TempDir Path tmpDir) throws Exception {
        File fakeReplay = tmpDir.resolve("sample.replay").toFile();
        assertTrue(fakeReplay.createNewFile());
        File outRwtas = tmpDir.resolve("imported.rwtas").toFile();

        TasCommand cmd1 = new TasCommand(
                15, 0, 0, null, new long[]{86L}, null, TasWaypoint.move(400.0f, 520.5f),
                null, null, null, -1L, null, null, null,
                false, false, false, false, false, (short) 0, false, 0f, 0f, 0);
        TasCommand cmd2 = new TasCommand(
                45, 0, 0, null, new long[]{86L, 87L}, null, TasWaypoint.targetUnit("attack", 210L),
                null, null, null, -1L, null, null, null,
                false, true, false, false, false, (short) 0, false, 0f, 0f, 0);

        Map<Integer, Integer> byTeam = new LinkedHashMap<Integer, Integer>();
        byTeam.put(Integer.valueOf(0), Integer.valueOf(2));
        byTeam.put(Integer.valueOf(1), Integer.valueOf(5));

        ReplayImporter importer = new ReplayImporter(new ReplayImporter.ReplayImportBackend() {
            @Override
            public ReplayImporter.ParsedReplay parseReplay(
                    File replayFile,
                    Integer filterTeamOverride,
                    boolean includeAllTeams,
                    boolean includeSystemCommands) {
                return new ReplayImporter.ParsedReplay(
                        replayFile,
                        "1.15",
                        176,
                        96,
                        "maps/normal/l010;[demo]mission_1__-__Dividing_River.tmx",
                        "l010;[demo]mission_1__-__Dividing_River",
                        "campaign",
                        true,
                        12345,
                        -1,
                        0,
                        0,
                        includeAllTeams,
                        7,
                        5,
                        0,
                        2,
                        1,
                        600,
                        9600,
                        byTeam,
                        Arrays.asList(cmd2, cmd1),
                        Collections.<String>emptyList());
            }
        });

        ReplayImporter.ImportResult res = importer.importReplay(fakeReplay, outRwtas, null, false, false);
        assertNotNull(res);
        assertTrue(outRwtas.isFile());
        assertEquals(2, res.getMovie().getTotalCommandCount());
        assertEquals(12345, res.getMovie().getHeader().getInitialSeed());
        assertEquals(-1, res.getMovie().getHeader().getAiDifficulty());
        assertEquals(600, res.getMovie().getHeader().getTotalTicks());
        assertEquals("RW-TAS Import", res.getMovie().getHeader().getAuthor());
        assertEquals("Imported from sample.replay", res.getMovie().getHeader().getDescription());
        assertTrue(res.getMovie().getHeader().getCreatedUtc().endsWith("Z"));

        // Reload saved .rwtas from disk and verify round-trip ordering and coordinates
        TasMovie reloaded = RwtasCodec.readFile(outRwtas);
        assertEquals(2, reloaded.getTotalCommandCount());
        List<TasCommand> sorted = reloaded.getAllCommandsSorted();
        assertEquals(15, sorted.get(0).tick);
        assertEquals(45, sorted.get(1).tick);
        assertEquals(520.5f, sorted.get(0).waypoint.y, 0.0f);
        assertEquals(210L, sorted.get(1).waypoint.targetUnitId);

        Map<String, Object> map = res.toTelemetryMap(true);
        assertEquals(Boolean.TRUE, map.get("ok"));
        assertEquals(Integer.valueOf(2), map.get("importedCommands"));
        assertEquals(Integer.valueOf(5), map.get("skippedOtherTeamCommands"));
        assertEquals(Integer.valueOf(0), map.get("initialIgtMs"));
        assertEquals(Boolean.FALSE, map.get("sandboxMode"));
        assertNotNull(map.get("movie"));

        // Strictly refuse writing inside Steam Rusted Warfare directory
        File steamTarget = new File(STEAM_RW_DIR, "illegal_import.rwtas");
        assertThrows(IOException.class, () -> importer.importReplay(fakeReplay, steamTarget, null, false, false));

        // Reject missing source file
        assertThrows(IOException.class, () -> importer.importReplay(
                tmpDir.resolve("missing.replay").toFile(), null, null, false, false));
    }

    @Test
    void liveParserReadsRealRw115ReplayFileAndMatchesSiblingRwtas() throws Exception {
        Assumptions.assumeTrue(GAME_LIB_JAR.isFile(), "Steam game-lib.jar not present; skipping live .replay parse test");

        File runsDir = new File("runs");
        if (!runsDir.isDirectory()) {
            runsDir = new File("..", "runs");
        }
        File sampleReplay = new File(runsDir, "l010__demo_mission_1__-__Dividing_River_20261126_141654.replay");
        File siblingRwtas = new File(runsDir, "l010__demo_mission_1__-__Dividing_River_20261126_141654.rwtas");
        Assumptions.assumeTrue(sampleReplay.isFile() && siblingRwtas.isFile(),
                "Sample local .replay/.rwtas fixture not present; skipping");

        List<URL> urls = new ArrayList<URL>();
        urls.add(GAME_LIB_JAR.toURI().toURL());
        File[] jars = new File(STEAM_RW_DIR, "libs").listFiles((d, n) -> n.endsWith(".jar"));
        if (jars != null) {
            for (File j : jars) {
                urls.add(j.toURI().toURL());
            }
        }

        try (URLClassLoader loader = new URLClassLoader(urls.toArray(new URL[0]), getClass().getClassLoader())) {
            assertTrue(EngineBridge.ensureInitialized(loader));
            ReplayImporter importer = new ReplayImporter();
            ReplayImporter.ImportResult res = importer.importReplay(sampleReplay, null, null, false, false);
            TasMovie expected = RwtasCodec.readFile(siblingRwtas);

            assertEquals("1.15", res.parsed.replayRwVersion);
            assertEquals(176, res.parsed.replayGameCode);
            assertEquals(96, res.parsed.replaySaveVersion);
            assertTrue(res.parsed.hasGameSetup);
            assertEquals(expected.getHeader().getMapPath(), res.parsed.mapPath);
            assertEquals(expected.getHeader().getInitialSeed(), res.parsed.initialSeed);
            assertEquals(expected.getHeader().getAiDifficulty(), res.parsed.aiDifficulty);
            assertEquals(0, res.parsed.initialIgtMs);
            assertFalse(res.parsed.sandboxMode);
            assertEquals(0, res.parsed.detectedPlayerTeamId);
            assertEquals(expected.getTotalCommandCount(), res.getMovie().getTotalCommandCount());
            assertFalse(res.getMovie().getAllCommandsSorted().isEmpty());
            assertEquals(
                    expected.getAllCommandsSorted().get(0).tick,
                    res.getMovie().getAllCommandsSorted().get(0).tick);
        }
    }
}
