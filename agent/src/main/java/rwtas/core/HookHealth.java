package rwtas.core;

import rwtas.mappings.Rw115Mappings;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Tracks ASM bytecode hook-site counts, {@code EngineBridge} reflection binding health,
 * and detected Rusted Warfare binary version / game code so incompatible RW updates fail
 * fast with a loud warning in the log, in-game HUD, and IPC telemetry instead of failing silently.
 */
public final class HookHealth {

    private static final HookHealth GLOBAL = new HookHealth();

    private final Object lock = new Object();

    private final Map<String, Integer> observedCounts = new LinkedHashMap<String, Integer>();
    private final Map<String, Integer> expectedCounts = new LinkedHashMap<String, Integer>();
    private final List<String> transformErrors = new ArrayList<String>();
    private final Map<String, String> degradedHandles = new LinkedHashMap<String, String>();
    private final Map<String, String> subsystemErrors = new LinkedHashMap<String, String>();

    private int aiClassesTransformed;
    private int aiRngSitesTotal;
    private int customUnitClassesTransformed;

    private boolean bridgeInitAttempted;
    private boolean bridgeInitSucceeded;
    private String bridgeInitError = "";

    private boolean versionChecked;
    private String detectedVersion = "";
    private int detectedGameCode = -1;

    private String lastLoggedWarningSignature = "";

    public HookHealth() {
    }

    public static HookHealth global() {
        return GLOBAL;
    }

    /** Resets all recorded state (intended for isolated unit tests). */
    public void reset() {
        synchronized (lock) {
            observedCounts.clear();
            expectedCounts.clear();
            transformErrors.clear();
            degradedHandles.clear();
            subsystemErrors.clear();
            aiClassesTransformed = 0;
            aiRngSitesTotal = 0;
            customUnitClassesTransformed = 0;
            bridgeInitAttempted = false;
            bridgeInitSucceeded = false;
            bridgeInitError = "";
            versionChecked = false;
            detectedVersion = "";
            detectedGameCode = -1;
            lastLoggedWarningSignature = "";
        }
    }

    public void recordHookCount(String hookKey, int observed, int expected) {
        if (hookKey == null || hookKey.isEmpty()) {
            return;
        }
        synchronized (lock) {
            observedCounts.put(hookKey, Integer.valueOf(observed));
            expectedCounts.put(hookKey, Integer.valueOf(expected));
        }
    }

    public void recordAiClass(int rngSites) {
        synchronized (lock) {
            aiClassesTransformed++;
            aiRngSitesTotal += Math.max(0, rngSites);
        }
    }

    public void recordCustomUnitClass() {
        synchronized (lock) {
            customUnitClassesTransformed++;
        }
    }

    public int getCustomUnitClassesTransformed() {
        synchronized (lock) {
            return customUnitClassesTransformed;
        }
    }

    public void recordDegradedHandle(String handleKey, String reason) {
        if (handleKey == null || handleKey.isEmpty()) {
            return;
        }
        synchronized (lock) {
            if (degradedHandles.size() < 64) {
                degradedHandles.put(handleKey, reason != null ? reason : "unavailable");
            }
        }
    }

    public void recordSubsystemHealth(String subsystemName, boolean healthy, String errorMessage) {
        if (subsystemName == null || subsystemName.isEmpty()) {
            return;
        }
        synchronized (lock) {
            if (healthy) {
                subsystemErrors.remove(subsystemName);
            } else {
                subsystemErrors.put(subsystemName, errorMessage != null ? errorMessage : "initialization failed");
            }
        }
    }

    public void recordTransformError(String className, Throwable error) {
        String msg = (className != null ? className : "<unknown>")
                + ": " + (error != null ? error.toString() : "unknown error");
        synchronized (lock) {
            if (transformErrors.size() < 32) {
                transformErrors.add(msg);
            }
        }
    }

    public void recordBridgeInit(boolean succeeded, String errorMessage) {
        synchronized (lock) {
            bridgeInitAttempted = true;
            bridgeInitSucceeded = succeeded;
            bridgeInitError = errorMessage != null ? errorMessage : "";
        }
    }

    public void recordDetectedEngineVersion(String version, int gameCode) {
        synchronized (lock) {
            versionChecked = true;
            detectedVersion = version != null ? version.trim() : "";
            detectedGameCode = gameCode;
        }
    }

    public boolean isVersionChecked() {
        synchronized (lock) {
            return versionChecked;
        }
    }

    public boolean isHealthy() {
        return evaluateWarnings().isEmpty();
    }

    public boolean hasWarnings() {
        return !isHealthy();
    }

    public List<String> evaluateWarnings() {
        synchronized (lock) {
            List<String> warnings = new ArrayList<String>();
            if (bridgeInitAttempted && !bridgeInitSucceeded) {
                warnings.add("EngineBridge reflection binding failed for RW "
                        + Rw115Mappings.EXPECTED_RW_VERSION_PREFIX
                        + (bridgeInitError.isEmpty() ? "" : (": " + bridgeInitError)));
            }
            for (Map.Entry<String, String> entry : subsystemErrors.entrySet()) {
                warnings.add("Bridge subsystem '" + entry.getKey() + "' degraded: " + entry.getValue());
            }
            for (Map.Entry<String, String> entry : degradedHandles.entrySet()) {
                warnings.add("Optional bridge handle '" + entry.getKey() + "' degraded: " + entry.getValue());
            }
            if (versionChecked) {
                if (!isExpectedVersionString(detectedVersion)) {
                    warnings.add("Detected RW version '"
                            + (detectedVersion.isEmpty() ? "<unknown>" : detectedVersion)
                            + "' (expected " + Rw115Mappings.EXPECTED_RW_VERSION_PREFIX + ")");
                }
                if (detectedGameCode != Rw115Mappings.EXPECTED_RW_GAME_CODE) {
                    warnings.add("Detected RW gameCode " + detectedGameCode
                            + " (expected " + Rw115Mappings.EXPECTED_RW_GAME_CODE + ")");
                }
            }
            for (String err : transformErrors) {
                warnings.add("ASM transform error on " + err);
            }
            for (Map.Entry<String, Integer> entry : expectedCounts.entrySet()) {
                String key = entry.getKey();
                int expected = entry.getValue().intValue();
                Integer obsObj = observedCounts.get(key);
                int observed = obsObj != null ? obsObj.intValue() : 0;
                if (observed != expected) {
                    warnings.add("Hook '" + key + "' matched " + observed + " site(s) (expected " + expected + ")");
                }
            }
            if (aiClassesTransformed >= 5 && aiRngSitesTotal == 0) {
                warnings.add("AI deterministic RNG hooks matched 0 site(s) across "
                        + aiClassesTransformed + " AI classes");
            }
            return Collections.unmodifiableList(warnings);
        }
    }

    public String getSummary() {
        List<String> warnings = evaluateWarnings();
        synchronized (lock) {
            if (warnings.isEmpty()) {
                if (versionChecked) {
                    return "OK (RW " + detectedVersion + ", code " + detectedGameCode + ")";
                }
                return "OK";
            }
            return "INCOMPATIBLE (" + warnings.size() + " warning"
                    + (warnings.size() == 1 ? "" : "s") + "): " + warnings.get(0);
        }
    }

    /**
     * Emits a loud multi-line warning banner to {@link TasLogger} once per unique warning set.
     */
    public void logLoudWarningIfUnhealthy() {
        List<String> warnings = evaluateWarnings();
        if (warnings.isEmpty()) {
            return;
        }
        StringBuilder sig = new StringBuilder();
        for (String w : warnings) {
            sig.append(w).append('\n');
        }
        String signature = sig.toString();
        synchronized (lock) {
            if (signature.equals(lastLoggedWarningSignature)) {
                return;
            }
            lastLoggedWarningSignature = signature;
        }
        TasLogger.warn("========================================================================");
        TasLogger.warn("RW-TAS COMPATIBILITY / HOOK-HEALTH WARNING!");
        TasLogger.warn("RW-TAS targets Steam Rusted Warfare v" + Rw115Mappings.EXPECTED_RW_VERSION_PREFIX
                + " (gameCode " + Rw115Mappings.EXPECTED_RW_GAME_CODE + ").");
        for (String w : warnings) {
            TasLogger.warn("  - " + w);
        }
        TasLogger.warn("Determinism and TAS hooks may not function correctly on this RW binary.");
        TasLogger.warn("========================================================================");
    }

    public Map<String, Object> toTelemetryMap() {
        List<String> warnings = evaluateWarnings();
        synchronized (lock) {
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("healthy", Boolean.valueOf(warnings.isEmpty()));
            out.put("expectedVersion", Rw115Mappings.EXPECTED_RW_VERSION_PREFIX);
            out.put("expectedGameCode", Integer.valueOf(Rw115Mappings.EXPECTED_RW_GAME_CODE));
            out.put("versionChecked", Boolean.valueOf(versionChecked));
            out.put("detectedVersion", detectedVersion);
            out.put("detectedGameCode", Integer.valueOf(detectedGameCode));
            out.put("bridgeInitialized", Boolean.valueOf(bridgeInitSucceeded));
            out.put("bridgeError", bridgeInitError);

            Map<String, Object> counts = new LinkedHashMap<String, Object>();
            for (Map.Entry<String, Integer> entry : observedCounts.entrySet()) {
                counts.put(entry.getKey(), entry.getValue());
            }
            counts.put("aiClassesTransformed", Integer.valueOf(aiClassesTransformed));
            counts.put("aiRngSitesTotal", Integer.valueOf(aiRngSitesTotal));
            counts.put("customUnitClassesTransformed", Integer.valueOf(customUnitClassesTransformed));
            out.put("hookCounts", counts);

            Map<String, Object> degraded = new LinkedHashMap<String, Object>();
            for (Map.Entry<String, String> entry : degradedHandles.entrySet()) {
                degraded.put(entry.getKey(), entry.getValue());
            }
            out.put("degradedHandles", degraded);

            Map<String, Object> subErrs = new LinkedHashMap<String, Object>();
            for (Map.Entry<String, String> entry : subsystemErrors.entrySet()) {
                subErrs.put(entry.getKey(), entry.getValue());
            }
            out.put("degradedSubsystems", subErrs);

            List<Object> warnList = new ArrayList<Object>(warnings.size());
            warnList.addAll(warnings);
            out.put("warnings", warnList);
            out.put("summary", getSummary());
            return out;
        }
    }

    public static boolean isExpectedVersionString(String version) {
        if (version == null) {
            return false;
        }
        String trimmed = version.trim();
        String expected = Rw115Mappings.EXPECTED_RW_VERSION_PREFIX;
        if (trimmed.equals(expected)) {
            return true;
        }
        if (trimmed.startsWith(expected)) {
            char next = trimmed.charAt(expected.length());
            return !Character.isDigit(next);
        }
        return false;
    }
}
