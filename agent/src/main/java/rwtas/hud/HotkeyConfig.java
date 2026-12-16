package rwtas.hud;

import rwtas.core.TasLogger;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Configurable LWJGL / Slick2D hotkey map with keyboard-layout presets (US, QWERTZ, AZERTY,
 * NORDIC, LAPTOP, NUMPAD) and optional UTF-8 {@code .properties} persistence outside Steam.
 */
public final class HotkeyConfig {

    /** Unbound / disabled key code sentinel. */
    public static final int KEY_NONE = 0;

    /** Logical TAS hotkey actions supported by {@link HotkeyManager}. */
    public enum Action {
        PAUSE("pause", "Pause / Resume", HotkeyManager.KEY_F8),
        PAUSE_ALT("pause_alt", "Pause / Resume (Alt)", HotkeyManager.KEY_PAUSE),
        STEP_1("step_1", "Step +1 Tick", HotkeyManager.KEY_PERIOD),
        STEP_10("step_10", "Step +10 Ticks", HotkeyManager.KEY_COMMA),
        STEP_60("step_60", "Step +60 Ticks", HotkeyManager.KEY_SLASH),
        SPEED_DOWN("speed_down", "Decrease Speed", HotkeyManager.KEY_LBRACKET),
        SPEED_UP("speed_up", "Increase Speed", HotkeyManager.KEY_RBRACKET),
        TURBO("turbo", "Toggle Turbo", HotkeyManager.KEY_BACKSLASH),
        HUD_CYCLE("hud_cycle", "Cycle HUD (Shift: Waypoint Overlay)", HotkeyManager.KEY_F7),
        OVERLAY_TOGGLE("overlay_toggle", "Toggle Waypoint Overlay", 210),
        HASH_CAPTURE("hash_capture", "Capture SHA-256 Hash", HotkeyManager.KEY_F9),
        MOVIE_MODE("movie_mode", "Toggle Play/R+W (Shift: Start/Stop Rec)", HotkeyManager.KEY_F10),
        MOVIE_SAVE("movie_save", "Save .rwtas (Shift: Reload)", HotkeyManager.KEY_F11),
        REPLAY_EXPORT("replay_export", "Export .replay (Shift: Live/Cancel)", HotkeyManager.KEY_F12),
        GREENZONE_REWIND("greenzone_rewind", "Rewind GZ (Shift: Rewind T0)", HotkeyManager.KEY_BACK),
        CLEAR_STAGED("clear_staged", "Clear Staged Player Orders", HotkeyManager.KEY_DELETE),
        SAVESTATE_1("savestate_1", "Load Slot 1 (Shift: Save)", HotkeyManager.KEY_F1),
        SAVESTATE_2("savestate_2", "Load Slot 2 (Shift: Save)", HotkeyManager.KEY_F2),
        SAVESTATE_3("savestate_3", "Load Slot 3 (Shift: Save)", HotkeyManager.KEY_F3),
        SAVESTATE_4("savestate_4", "Load Slot 4 (Shift: Save)", HotkeyManager.KEY_F4),
        SAVESTATE_5("savestate_5", "Load Slot 5 (Shift: Save)", HotkeyManager.KEY_F5),
        SAVESTATE_6("savestate_6", "Load Slot 6 (Shift: Save)", HotkeyManager.KEY_F6);

        public final String propertyKey;
        public final String description;
        public final int defaultKeyCode;

        Action(String propertyKey, String description, int defaultKeyCode) {
            this.propertyKey = propertyKey;
            this.description = description;
            this.defaultKeyCode = defaultKeyCode;
        }

        public static Action fromKey(String key) {
            if (key == null) {
                return null;
            }
            String norm = key.trim().toLowerCase(Locale.ROOT);
            for (Action a : values()) {
                if (a.propertyKey.equals(norm) || a.name().toLowerCase(Locale.ROOT).equals(norm)) {
                    return a;
                }
            }
            return null;
        }
    }

    private static final Map<String, Integer> NAME_TO_CODE = new LinkedHashMap<String, Integer>();
    private static final Map<Integer, String> CODE_TO_NAME = new LinkedHashMap<Integer, String>();
    private static final Map<Integer, String> CODE_TO_SHORT_LABEL = new LinkedHashMap<Integer, String>();

    static {
        registerKey("NONE", 0, "None");
        registerKey("1", 2, "1");
        registerKey("2", 3, "2");
        registerKey("3", 4, "3");
        registerKey("4", 5, "4");
        registerKey("5", 6, "5");
        registerKey("6", 7, "6");
        registerKey("7", 8, "7");
        registerKey("8", 9, "8");
        registerKey("9", 10, "9");
        registerKey("0", 11, "0");
        registerKey("MINUS", 12, "-");
        registerKey("EQUALS", 13, "=");
        registerKey("BACK", 14, "Bksp");
        registerKey("TAB", 15, "Tab");
        registerKey("Q", 16, "Q");
        registerKey("W", 17, "W");
        registerKey("E", 18, "E");
        registerKey("R", 19, "R");
        registerKey("T", 20, "T");
        registerKey("Y", 21, "Y");
        registerKey("U", 22, "U");
        registerKey("I", 23, "I");
        registerKey("O", 24, "O");
        registerKey("P", 25, "P");
        registerKey("LBRACKET", 26, "[");
        registerKey("RBRACKET", 27, "]");
        registerKey("A", 30, "A");
        registerKey("S", 31, "S");
        registerKey("D", 32, "D");
        registerKey("F", 33, "F");
        registerKey("G", 34, "G");
        registerKey("H", 35, "H");
        registerKey("J", 36, "J");
        registerKey("K", 37, "K");
        registerKey("L", 38, "L");
        registerKey("SEMICOLON", 39, ";");
        registerKey("APOSTROPHE", 40, "'");
        registerKey("GRAVE", 41, "`");
        registerKey("BACKSLASH", 43, "\\");
        registerKey("Z", 44, "Z");
        registerKey("X", 45, "X");
        registerKey("C", 46, "C");
        registerKey("V", 47, "V");
        registerKey("B", 48, "B");
        registerKey("N", 49, "N");
        registerKey("M", 50, "M");
        registerKey("COMMA", 51, ",");
        registerKey("PERIOD", 52, ".");
        registerKey("SLASH", 53, "/");
        registerKey("MULTIPLY", 55, "Num*");
        registerKey("SPACE", 57, "Space");
        registerKey("F1", 59, "F1");
        registerKey("F2", 60, "F2");
        registerKey("F3", 61, "F3");
        registerKey("F4", 62, "F4");
        registerKey("F5", 63, "F5");
        registerKey("F6", 64, "F6");
        registerKey("F7", 65, "F7");
        registerKey("F8", 66, "F8");
        registerKey("F9", 67, "F9");
        registerKey("F10", 68, "F10");
        registerKey("SCROLL", 70, "ScrLk");
        registerKey("NUMPAD7", 71, "Num7");
        registerKey("NUMPAD8", 72, "Num8");
        registerKey("NUMPAD9", 73, "Num9");
        registerKey("SUBTRACT", 74, "Num-");
        registerKey("NUMPAD4", 75, "Num4");
        registerKey("NUMPAD5", 76, "Num5");
        registerKey("NUMPAD6", 77, "Num6");
        registerKey("ADD", 78, "Num+");
        registerKey("NUMPAD1", 79, "Num1");
        registerKey("NUMPAD2", 80, "Num2");
        registerKey("NUMPAD3", 81, "Num3");
        registerKey("NUMPAD0", 82, "Num0");
        registerKey("DECIMAL", 83, "Num.");
        registerKey("F11", 87, "F11");
        registerKey("F12", 88, "F12");
        registerKey("DIVIDE", 181, "Num/");
        registerKey("PAUSE", 197, "Pause");
        registerKey("HOME", 199, "Home");
        registerKey("PRIOR", 201, "PgUp");
        registerKey("END", 207, "End");
        registerKey("NEXT", 209, "PgDn");
        registerKey("INSERT", 210, "Ins");
        registerKey("DELETE", 211, "Del");
    }

    private static void registerKey(String name, int code, String shortLabel) {
        Integer boxed = Integer.valueOf(code);
        NAME_TO_CODE.put(name, boxed);
        CODE_TO_NAME.put(boxed, name);
        CODE_TO_SHORT_LABEL.put(boxed, shortLabel);
    }

    private final Object lock = new Object();
    private final EnumMap<Action, Integer> bindings = new EnumMap<Action, Integer>(Action.class);
    private String presetName = "US";
    private File backingFile;

    public HotkeyConfig() {
        resetDefaults();
    }

    public static Map<String, Integer> getKnownKeyNames() {
        return Collections.unmodifiableMap(NAME_TO_CODE);
    }

    /** Resolves an LWJGL key name (e.g. {@code "F8"}, {@code "KEY_PERIOD"}, {@code "PERIOD"}) or scan code integer. */
    public static int parseKeySpec(String spec, int fallback) {
        if (spec == null) {
            return fallback;
        }
        String trimmed = spec.trim();
        if (trimmed.isEmpty()) {
            return fallback;
        }
        String upper = trimmed.toUpperCase(Locale.ROOT);
        if ("BACKSPACE".equals(upper)) {
            upper = "BACK";
        } else if ("DEL".equals(upper)) {
            upper = "DELETE";
        } else if ("INS".equals(upper)) {
            upper = "INSERT";
        } else if ("PGUP".equals(upper) || "PAGEUP".equals(upper)) {
            upper = "PRIOR";
        } else if ("PGDN".equals(upper) || "PAGEDOWN".equals(upper)) {
            upper = "NEXT";
        } else if (upper.startsWith("KEY_")) {
            upper = upper.substring(4);
        }
        Integer named = NAME_TO_CODE.get(upper);
        if (named != null) {
            return named.intValue();
        }
        try {
            int code = Integer.parseInt(upper);
            return (code >= 0 && code <= 255) ? code : fallback;
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    public static String keyCodeToName(int keyCode) {
        String name = CODE_TO_NAME.get(Integer.valueOf(keyCode));
        return name != null ? name : String.valueOf(keyCode);
    }

    public static String keyCodeToShortLabel(int keyCode) {
        String label = CODE_TO_SHORT_LABEL.get(Integer.valueOf(keyCode));
        return label != null ? label : ("K" + keyCode);
    }

    public void resetDefaults() {
        synchronized (lock) {
            presetName = "US";
            for (Action a : Action.values()) {
                bindings.put(a, Integer.valueOf(a.defaultKeyCode));
            }
        }
    }

    /**
     * Applies a named keyboard layout preset: {@code US}, {@code QWERTZ}, {@code AZERTY},
     * {@code NORDIC}, {@code LAPTOP}, or {@code NUMPAD}.
     */
    public boolean applyPreset(String preset) {
        if (preset == null || preset.trim().isEmpty()) {
            return false;
        }
        String norm = preset.trim().toUpperCase(Locale.ROOT);
        synchronized (lock) {
            resetDefaults();
            if ("US".equals(norm) || "DEFAULT".equals(norm)) {
                presetName = "US";
                return true;
            }
            if ("QWERTZ".equals(norm)) {
                presetName = "QWERTZ";
                bindings.put(Action.SPEED_DOWN, Integer.valueOf(parseKeySpec("MINUS", 12)));
                bindings.put(Action.SPEED_UP, Integer.valueOf(parseKeySpec("EQUALS", 13)));
                bindings.put(Action.TURBO, Integer.valueOf(parseKeySpec("BACKSLASH", 43)));
                bindings.put(Action.PAUSE_ALT, Integer.valueOf(parseKeySpec("END", 207)));
                return true;
            }
            if ("AZERTY".equals(norm)) {
                presetName = "AZERTY";
                bindings.put(Action.SPEED_DOWN, Integer.valueOf(parseKeySpec("MINUS", 12)));
                bindings.put(Action.SPEED_UP, Integer.valueOf(parseKeySpec("EQUALS", 13)));
                bindings.put(Action.TURBO, Integer.valueOf(parseKeySpec("MULTIPLY", 55)));
                bindings.put(Action.PAUSE_ALT, Integer.valueOf(parseKeySpec("END", 207)));
                return true;
            }
            if ("NORDIC".equals(norm)) {
                presetName = "NORDIC";
                bindings.put(Action.SPEED_DOWN, Integer.valueOf(parseKeySpec("MINUS", 12)));
                bindings.put(Action.SPEED_UP, Integer.valueOf(parseKeySpec("EQUALS", 13)));
                bindings.put(Action.TURBO, Integer.valueOf(parseKeySpec("BACKSLASH", 43)));
                bindings.put(Action.PAUSE_ALT, Integer.valueOf(parseKeySpec("END", 207)));
                return true;
            }
            if ("LAPTOP".equals(norm)) {
                presetName = "LAPTOP";
                bindings.put(Action.PAUSE, Integer.valueOf(parseKeySpec("F8", 66)));
                bindings.put(Action.PAUSE_ALT, Integer.valueOf(parseKeySpec("GRAVE", 41)));
                bindings.put(Action.SPEED_DOWN, Integer.valueOf(parseKeySpec("MINUS", 12)));
                bindings.put(Action.SPEED_UP, Integer.valueOf(parseKeySpec("EQUALS", 13)));
                bindings.put(Action.OVERLAY_TOGGLE, Integer.valueOf(parseKeySpec("HOME", 199)));
                return true;
            }
            if ("NUMPAD".equals(norm)) {
                presetName = "NUMPAD";
                bindings.put(Action.PAUSE_ALT, Integer.valueOf(parseKeySpec("NUMPAD0", 82)));
                bindings.put(Action.STEP_1, Integer.valueOf(parseKeySpec("NUMPAD1", 79)));
                bindings.put(Action.STEP_10, Integer.valueOf(parseKeySpec("NUMPAD2", 80)));
                bindings.put(Action.STEP_60, Integer.valueOf(parseKeySpec("NUMPAD3", 81)));
                bindings.put(Action.SPEED_DOWN, Integer.valueOf(parseKeySpec("SUBTRACT", 74)));
                bindings.put(Action.SPEED_UP, Integer.valueOf(parseKeySpec("ADD", 78)));
                bindings.put(Action.TURBO, Integer.valueOf(parseKeySpec("MULTIPLY", 55)));
                bindings.put(Action.OVERLAY_TOGGLE, Integer.valueOf(parseKeySpec("DIVIDE", 181)));
                return true;
            }
            return false;
        }
    }

    public String getPresetName() {
        synchronized (lock) {
            return presetName;
        }
    }

    public int getKeyCode(Action action) {
        synchronized (lock) {
            Integer code = bindings.get(action);
            return code != null ? code.intValue() : action.defaultKeyCode;
        }
    }

    public String getShortLabel(Action action) {
        return keyCodeToShortLabel(getKeyCode(action));
    }

    public void setKeyCode(Action action, int keyCode) {
        if (action == null) {
            return;
        }
        int clamped = (keyCode >= 0 && keyCode <= 255) ? keyCode : KEY_NONE;
        synchronized (lock) {
            bindings.put(action, Integer.valueOf(clamped));
        }
    }

    public boolean setKeyBySpec(Action action, String spec) {
        if (action == null) {
            return false;
        }
        int parsed = parseKeySpec(spec, -1);
        if (parsed < 0) {
            return false;
        }
        setKeyCode(action, parsed);
        return true;
    }

    /** Finds the first bound {@link Action} for an LWJGL key scan code, or {@code null} if unbound. */
    public Action findActionForKeyCode(int keyCode) {
        if (keyCode <= 0) {
            return null;
        }
        synchronized (lock) {
            for (Action a : Action.values()) {
                Integer bound = bindings.get(a);
                if (bound != null && bound.intValue() == keyCode) {
                    return a;
                }
            }
        }
        return null;
    }

    public File getBackingFile() {
        synchronized (lock) {
            return backingFile;
        }
    }

    public void setBackingFile(File file) {
        synchronized (lock) {
            backingFile = file;
        }
    }

    /** Loads preset and per-action overrides from a UTF-8 {@code .properties} file (read-only safe). */
    public boolean loadFromFile(File file) {
        if (file == null || !file.isFile()) {
            return false;
        }
        synchronized (lock) {
            backingFile = file;
            Map<String, String> parsed = new LinkedHashMap<String, String>();
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    String trimmed = line.trim();
                    if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith(";")) {
                        continue;
                    }
                    int eq = trimmed.indexOf('=');
                    if (eq <= 0) {
                        continue;
                    }
                    String k = trimmed.substring(0, eq).trim();
                    String v = trimmed.substring(eq + 1).trim();
                    parsed.put(k.toLowerCase(Locale.ROOT), v);
                }
            } catch (IOException e) {
                TasLogger.error("Failed to read hotkeys file: " + file.getAbsolutePath(), e);
                return false;
            }
            String preset = parsed.get("preset");
            if (preset != null && !preset.isEmpty()) {
                applyPreset(preset);
            }
            for (Map.Entry<String, String> entry : parsed.entrySet()) {
                if ("preset".equals(entry.getKey())) {
                    continue;
                }
                Action action = Action.fromKey(entry.getKey());
                if (action != null) {
                    int code = parseKeySpec(entry.getValue(), -1);
                    if (code >= 0) {
                        bindings.put(action, Integer.valueOf(code));
                    }
                }
            }
            TasLogger.info("Loaded hotkeys from " + file.getAbsolutePath() + " (preset=" + presetName + ").");
            return true;
        }
    }

    /** Persists current preset and bindings to a UTF-8 {@code .properties} file (refuses Steam dir). */
    public boolean saveToFile(File target) {
        File file = target != null ? target : getBackingFile();
        if (file == null) {
            return false;
        }
        File abs = file.getAbsoluteFile();
        if (TasLogger.isInsideReadOnlyGameInstallDir(abs)) {
            TasLogger.warn("Refused to write hotkeys file inside read-only Steam directory: " + abs.getAbsolutePath());
            return false;
        }
        File parent = abs.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs() && !parent.isDirectory()) {
            TasLogger.warn("Failed to create parent directory for hotkeys file: " + parent.getAbsolutePath());
            return false;
        }
        synchronized (lock) {
            backingFile = abs;
            try (BufferedWriter writer = new BufferedWriter(
                    new OutputStreamWriter(new FileOutputStream(abs, false), StandardCharsets.UTF_8))) {
                writer.write("# RW-TAS Configurable Hotkeys (LWJGL / Slick2D key names or scan codes)");
                writer.newLine();
                writer.write("# Presets: US, QWERTZ, AZERTY, NORDIC, LAPTOP, NUMPAD");
                writer.newLine();
                writer.write("preset=" + presetName);
                writer.newLine();
                for (Action a : Action.values()) {
                    writer.write(a.propertyKey + "=" + keyCodeToName(getKeyCode(a)));
                    writer.newLine();
                }
                writer.flush();
                return true;
            } catch (IOException e) {
                TasLogger.error("Failed to save hotkeys file: " + abs.getAbsolutePath(), e);
                return false;
            }
        }
    }

    /** Returns a JSON-RPC friendly snapshot of current preset, bindings, and available presets/keys. */
    public Map<String, Object> toTelemetryMap() {
        synchronized (lock) {
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("preset", presetName);
            out.put("file", backingFile != null ? backingFile.getAbsolutePath() : "");
            Map<String, Object> map = new LinkedHashMap<String, Object>();
            Map<String, Object> codes = new LinkedHashMap<String, Object>();
            for (Action a : Action.values()) {
                int code = getKeyCode(a);
                map.put(a.propertyKey, keyCodeToName(code));
                codes.put(a.propertyKey, Integer.valueOf(code));
            }
            out.put("bindings", map);
            out.put("scanCodes", codes);
            return out;
        }
    }
}
