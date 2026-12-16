package rwtas.hud;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HotkeyConfigTest {

    @Test
    void defaultsAndPresetsMapDistinctLayoutKeys() {
        HotkeyConfig cfg = new HotkeyConfig();
        assertEquals("US", cfg.getPresetName());
        assertEquals(HotkeyManager.KEY_F8, cfg.getKeyCode(HotkeyConfig.Action.PAUSE));
        assertEquals(HotkeyManager.KEY_LBRACKET, cfg.getKeyCode(HotkeyConfig.Action.SPEED_DOWN));
        assertEquals(HotkeyConfig.Action.STEP_1, cfg.findActionForKeyCode(HotkeyManager.KEY_PERIOD));

        assertTrue(cfg.applyPreset("QWERTZ"));
        assertEquals("QWERTZ", cfg.getPresetName());
        assertEquals(12, cfg.getKeyCode(HotkeyConfig.Action.SPEED_DOWN)); // MINUS
        assertEquals(13, cfg.getKeyCode(HotkeyConfig.Action.SPEED_UP));   // EQUALS
        assertEquals(207, cfg.getKeyCode(HotkeyConfig.Action.PAUSE_ALT)); // END

        assertTrue(cfg.applyPreset("AZERTY"));
        assertEquals(55, cfg.getKeyCode(HotkeyConfig.Action.TURBO)); // MULTIPLY

        assertTrue(cfg.applyPreset("LAPTOP"));
        assertEquals(41, cfg.getKeyCode(HotkeyConfig.Action.PAUSE_ALT)); // GRAVE
        assertEquals(199, cfg.getKeyCode(HotkeyConfig.Action.OVERLAY_TOGGLE)); // HOME

        assertTrue(cfg.applyPreset("NUMPAD"));
        assertEquals(79, cfg.getKeyCode(HotkeyConfig.Action.STEP_1)); // NUMPAD1
        assertEquals(78, cfg.getKeyCode(HotkeyConfig.Action.SPEED_UP)); // ADD

        assertFalse(cfg.applyPreset("UNKNOWN_LAYOUT"));
    }

    @Test
    void parseKeySpecSupportsNamesAliasesPrefixAndScanCodes() {
        assertEquals(HotkeyManager.KEY_F8, HotkeyConfig.parseKeySpec("F8", -1));
        assertEquals(HotkeyManager.KEY_F8, HotkeyConfig.parseKeySpec("KEY_F8", -1));
        assertEquals(HotkeyManager.KEY_BACK, HotkeyConfig.parseKeySpec("BACKSPACE", -1));
        assertEquals(HotkeyManager.KEY_DELETE, HotkeyConfig.parseKeySpec("del", -1));
        assertEquals(210, HotkeyConfig.parseKeySpec("ins", -1));
        assertEquals(201, HotkeyConfig.parseKeySpec("PageUp", -1));
        assertEquals(0, HotkeyConfig.parseKeySpec("NONE", -1));
        assertEquals(45, HotkeyConfig.parseKeySpec("45", -1));
        assertEquals(-1, HotkeyConfig.parseKeySpec("NOT_A_KEY", -1));
    }

    @Test
    void saveAndLoadPropertiesRoundTripAndRefuseSteamDir(@TempDir Path tempDir) {
        HotkeyConfig cfg = new HotkeyConfig();
        cfg.applyPreset("NORDIC");
        cfg.setKeyBySpec(HotkeyConfig.Action.STEP_1, "K");
        cfg.setKeyBySpec(HotkeyConfig.Action.PAUSE_ALT, "NONE");

        File file = tempDir.resolve("rwtas-hotkeys.properties").toFile();
        assertTrue(cfg.saveToFile(file));
        assertTrue(file.isFile());

        HotkeyConfig loaded = new HotkeyConfig();
        assertTrue(loaded.loadFromFile(file));
        assertEquals("NORDIC", loaded.getPresetName());
        assertEquals(37, loaded.getKeyCode(HotkeyConfig.Action.STEP_1)); // K
        assertEquals(0, loaded.getKeyCode(HotkeyConfig.Action.PAUSE_ALT));
        assertNull(loaded.findActionForKeyCode(0));

        Map<String, Object> telemetry = loaded.toTelemetryMap();
        assertEquals("NORDIC", telemetry.get("preset"));

        File steamTarget = new File("C:\\Program Files (x86)\\Steam\\steamapps\\common\\Rusted Warfare\\rwtas-hotkeys.properties");
        assertFalse(loaded.saveToFile(steamTarget));
    }
}
