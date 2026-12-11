package rwtas.agent;

import rwtas.core.TasLogger;
import rwtas.core.TasRuntime;
import rwtas.hooks.TasClassTransformer;

import java.lang.instrument.Instrumentation;

/**
 * Standalone {@code -javaagent} entry point for Rusted Warfare 1.15 TAS.
 */
public final class RwTasAgent {

    private RwTasAgent() {
    }

    public static void premain(String agentArgs, Instrumentation inst) {
        TasRuntime runtime = TasRuntime.initialize(agentArgs);
        if (!runtime.getConfig().isEnabled()) {
            TasLogger.info("RW-TAS agent disabled via configuration; skipping bytecode hooks.");
            return;
        }
        inst.addTransformer(new TasClassTransformer(), false);
        TasLogger.info("RW-TAS JVM agent attached cleanly (Java "
                + System.getProperty("java.version") + ", "
                + System.getProperty("os.arch") + ").");
    }
}
