package rwtas.replay;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import rwtas.core.TasConfig;

import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReplayExporterTest {

    private static final class FakeCommand {
        final String label;
        final boolean player;

        FakeCommand(String label, boolean player) {
            this.label = label;
            this.player = player;
        }
    }

    private static final class FakeBackend implements ReplayExporter.ReplayStreamBackend {
        int tick = 0;
        int igtMs = 0;
        long checksum = 1000L;
        boolean victory = false;
        boolean defeat = false;
        String mapPath = "maps/normal/l010;[demo]mission_1__-__Dividing_River.tmx";
        int aiDifficulty = -2;
        List<Object> pending = new ArrayList<Object>();
        final List<String> events = new ArrayList<String>();

        int initialResyncCount = 0;

        @Override
        public Object openStream(DataOutputStream dataOut) {
            return dataOut;
        }

        @Override
        public int writeHeaderAndTickZeroSave(Object rwOutStream, Object engine, int aiDiff) throws IOException {
            DataOutputStream dos = (DataOutputStream) rwOutStream;
            dos.writeUTF("rustedWarfareReplay");
            dos.writeInt(176);
            dos.writeInt(96);
            events.add("HEADER_AND_T0_SAVE:diff=" + aiDiff + ":resync=" + initialResyncCount);
            return initialResyncCount;
        }

        @Override
        public void writeCommandBlock(Object rwOutStream, int t, Object rwCommand) throws IOException {
            FakeCommand fc = (FakeCommand) rwCommand;
            ((DataOutputStream) rwOutStream).writeUTF("rc:" + t + ":" + fc.label);
            events.add("RC:" + t + ":" + fc.label + ":" + (fc.player ? "P" : "AI"));
        }

        @Override
        public void writeChecksumBlock(Object rwOutStream, int t, long cs) throws IOException {
            ((DataOutputStream) rwOutStream).writeUTF("cs:" + t + ":" + cs);
            events.add("CS:" + t + ":" + cs);
        }

        @Override
        public void writeWaitBlock(Object rwOutStream, int targetTick) throws IOException {
            ((DataOutputStream) rwOutStream).writeUTF("wait:" + targetTick);
            events.add("WAIT:" + targetTick);
        }

        @Override
        public void writeEndAndMetaData(Object rwOutStream, int endTick, int endIgtMs, int commandCount, int resyncCount) throws IOException {
            ((DataOutputStream) rwOutStream).writeUTF("end:" + endTick + ":" + endIgtMs + ":" + commandCount + ":" + resyncCount);
            events.add("END:" + endTick + ":" + endIgtMs + ":" + commandCount + ":" + resyncCount);
        }

        @Override
        public int getTick(Object engine) {
            return tick;
        }

        @Override
        public int getIgtMs(Object engine) {
            return igtMs;
        }

        @Override
        public long getReplayChecksum(Object engine) {
            return checksum;
        }

        @Override
        public boolean isVictory(Object engine) {
            return victory;
        }

        @Override
        public boolean isDefeat(Object engine) {
            return defeat;
        }

        @Override
        public String getMapPath(Object engine) {
            return mapPath;
        }

        @Override
        public int getSettingsAiDifficulty(Object engine) {
            return aiDifficulty;
        }

        @Override
        public List<Object> getPendingCommands(Object engine) {
            return pending;
        }

        @Override
        public boolean isPlayerCommand(Object engine, Object rwCommand) {
            return ((FakeCommand) rwCommand).player;
        }
    }

    @Test
    void recordsPlayerAndAiCommandsWithPeriodicAndFinalChecksums(@TempDir Path tempDir) {
        FakeBackend backend = new FakeBackend();
        ReplayExporter exporter = new ReplayExporter(TasConfig.load(null), backend);
        File out = tempDir.resolve("mission1.replay").toFile();
        Object dummyEngine = new Object();

        backend.initialResyncCount = 1;
        assertTrue(exporter.startExport(dummyEngine, out, -2, 100, true, true));
        assertTrue(exporter.isExporting());

        // Emit 7 commands across ticks 5 and 20 (4 player + 3 AI) -> triggers periodic CS after 6th cmd
        backend.tick = 5;
        backend.igtMs = 80;
        backend.checksum = 5001L;
        backend.pending = Arrays.<Object>asList(
                new FakeCommand("p1", true),
                new FakeCommand("ai1", false),
                new FakeCommand("p2", true));
        exporter.onBeforeCommandExecute(dummyEngine);
        exporter.onAfterCommandExecute(dummyEngine);
        backend.tick = 6;
        backend.igtMs = 96;
        assertNull(exporter.onAfterSimTick(dummyEngine));

        backend.tick = 20;
        backend.igtMs = 320;
        backend.checksum = 5002L;
        backend.pending = Arrays.<Object>asList(
                new FakeCommand("ai2", false),
                new FakeCommand("p3", true),
                new FakeCommand("ai3", false),
                new FakeCommand("p4", true));
        exporter.onBeforeCommandExecute(dummyEngine);
        exporter.onAfterCommandExecute(dummyEngine);
        backend.tick = 21;
        backend.igtMs = 336;
        assertNull(exporter.onAfterSimTick(dummyEngine));

        // Reach targetEndTick 100 -> auto-finishes with WAIT + final CS + END
        backend.tick = 100;
        backend.igtMs = 1600;
        backend.checksum = 9999L;
        ReplayExporter.ExportSummary summary = exporter.onAfterSimTick(dummyEngine);

        assertNotNull(summary);
        assertFalse(exporter.isExporting());
        assertTrue(out.isFile());
        assertFalse(new File(out.getParentFile(), out.getName() + ".tmp").exists());
        assertEquals(0, summary.startTick);
        assertEquals(100, summary.endTick);
        assertEquals(1600, summary.endIgtMs);
        assertEquals(7, summary.totalCommands);
        assertEquals(4, summary.playerCommands);
        assertEquals(3, summary.aiCommands);
        assertEquals(2, summary.checksumBlocks); // 1 periodic at T20 + 1 terminal at T100
        assertEquals(9999L, summary.finalReplayChecksum);
        assertFalse(summary.victory);
        assertTrue(summary.fileSizeBytes > 0);
        assertEquals(64, summary.fileSha256.length());

        assertEquals(
                Arrays.asList(
                        "HEADER_AND_T0_SAVE:diff=-2:resync=1",
                        "RC:5:p1:P",
                        "RC:5:ai1:AI",
                        "RC:5:p2:P",
                        "RC:20:ai2:AI",
                        "RC:20:p3:P",
                        "RC:20:ai3:AI",
                        "RC:20:p4:P",
                        "CS:20:5002",
                        "WAIT:100",
                        "CS:100:9999",
                        "END:100:1600:7:1"),
                backend.events);
    }

    @Test
    void zeroCommandReplayOmitsTerminalChecksumAfterWait(@TempDir Path tempDir) {
        FakeBackend backend = new FakeBackend();
        ReplayExporter exporter = new ReplayExporter(TasConfig.load(null), backend);
        File out = tempDir.resolve("empty.replay").toFile();
        Object dummyEngine = new Object();

        assertTrue(exporter.startExport(dummyEngine, out, 0, 50, false, false));
        backend.tick = 50;
        backend.igtMs = 800;
        backend.pending = Collections.emptyList();
        ReplayExporter.ExportSummary summary = exporter.finishExport(dummyEngine);

        assertNotNull(summary);
        assertEquals(0, summary.totalCommands);
        assertEquals(0, summary.checksumBlocks);
        assertEquals(
                Arrays.asList(
                        "HEADER_AND_T0_SAVE:diff=0:resync=0",
                        "WAIT:50",
                        "END:50:800:0:0"),
                backend.events);
    }

    @Test
    void autoFinishesOnVictoryAndCleansUpOnAbort(@TempDir Path tempDir) {
        FakeBackend backend = new FakeBackend();
        ReplayExporter exporter = new ReplayExporter(TasConfig.load(null), backend);
        File out = tempDir.resolve("victory.replay").toFile();
        Object dummyEngine = new Object();

        assertTrue(exporter.startExport(dummyEngine, out, 0, 5000, true, true));
        backend.tick = 42;
        backend.igtMs = 672;
        backend.pending = Collections.<Object>singletonList(new FakeCommand("rush", true));
        exporter.onBeforeCommandExecute(dummyEngine);
        exporter.onAfterCommandExecute(dummyEngine);
        backend.tick = 43;
        backend.igtMs = 688;
        backend.victory = true;
        backend.checksum = 7777L;

        ReplayExporter.ExportSummary summary = exporter.onAfterSimTick(dummyEngine);
        assertNotNull(summary);
        assertTrue(summary.victory);
        assertEquals(43, summary.victoryTick);
        assertEquals(688, summary.victoryIgtMs);
        assertTrue(out.isFile());

        // Abort test leaves no temp or final file
        File aborted = tempDir.resolve("aborted.replay").toFile();
        backend.victory = false;
        assertTrue(exporter.startExport(dummyEngine, aborted, 0, 100, false, false));
        File tmp = new File(aborted.getParentFile(), aborted.getName() + ".tmp");
        assertTrue(tmp.isFile());
        exporter.abortExport("test_abort");
        assertFalse(exporter.isExporting());
        assertFalse(tmp.exists());
        assertFalse(aborted.exists());
    }

    @Test
    void refusesWriteInsideReadOnlySteamDirectory() {
        FakeBackend backend = new FakeBackend();
        ReplayExporter exporter = new ReplayExporter(TasConfig.load(null), backend);
        File forbidden = new File("C:\\Program Files (x86)\\Steam\\steamapps\\common\\Rusted Warfare\\replays\\bad.replay");

        assertTrue(ReplayExporter.isInsideSteamGameDirectory(forbidden));
        assertFalse(exporter.startExport(new Object(), forbidden, 0, 100, false, false));
        assertFalse(exporter.isExporting());
        assertNotNull(exporter.getLastError());
        assertTrue(exporter.getLastError().contains("Steam"));
    }
}
