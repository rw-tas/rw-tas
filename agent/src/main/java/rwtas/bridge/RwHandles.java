package rwtas.bridge;

import rwtas.core.HookHealth;
import rwtas.core.TasLogger;
import rwtas.mappings.Rw115Mappings;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Map;

/**
 * Coordinator and field-type-checked reflection binder over RW 1.15's fault-isolated subsystem
 * handle registries ({@link CoreHandles}, {@link CommandHandles}, {@link SidecarHandles},
 * {@link TelemetryHandles}, {@link IntelHandles}, {@link ReplayHandles}).
 *
 * <p>Core bindings ({@link CoreHandles}) are mandatory for {@link EngineBridge} operation; every
 * other subsystem initializes independently so a failure in an optional or non-core handle degrades
 * only that subsystem and reports cleanly to {@link HookHealth} without disabling all of
 * {@link EngineBridge}.</p>
 */
final class RwHandles {

    private static final Object INIT_LOCK = new Object();
    static volatile boolean initialized;
    private static volatile boolean coreInitFailed;
    private static volatile ClassLoader boundClassLoader;

    private RwHandles() {
    }

    static boolean ensureInitialized(ClassLoader loader) {
        if (initialized && (loader == null || loader == boundClassLoader)) {
            return true;
        }
        if (coreInitFailed && (loader == null || loader == boundClassLoader)) {
            return false;
        }
        synchronized (INIT_LOCK) {
            if (initialized && (loader == null || loader == boundClassLoader)) {
                return true;
            }
            if (coreInitFailed && (loader == null || loader == boundClassLoader)) {
                return false;
            }
            ClassLoader cl = loader != null ? loader : ClassLoader.getSystemClassLoader();
            HookHealth health = HookHealth.global();

            // 1. Core handles are mandatory (GameEngine, GameLogic, NetworkEngine MP lock, Slick2D).
            try {
                CoreHandles.bind(cl, health);
                health.recordSubsystemHealth("CoreHandles", true, "");
            } catch (Throwable t) {
                boundClassLoader = loader;
                initialized = false;
                coreInitFailed = true;
                String msg = formatError(t);
                health.recordSubsystemHealth("CoreHandles", false, msg);
                health.recordBridgeInit(false, msg);
                health.logLoudWarningIfUnhealthy();
                TasLogger.error("Failed to initialize CoreHandles — verify RW 1.15 mappings", t);
                return false;
            }

            // 2. Non-core subsystems initialize independently (fault-isolated).
            initSubsystem("CommandHandles", health, new SubsystemBinder() {
                @Override
                public void bind() throws Throwable {
                    CommandHandles.bind(cl, health);
                }
            });
            initSubsystem("SidecarHandles", health, new SubsystemBinder() {
                @Override
                public void bind() throws Throwable {
                    SidecarHandles.bind(cl, health);
                }
            });
            initSubsystem("TelemetryHandles", health, new SubsystemBinder() {
                @Override
                public void bind() throws Throwable {
                    TelemetryHandles.bind(cl, health);
                }
            });
            initSubsystem("IntelHandles", health, new SubsystemBinder() {
                @Override
                public void bind() throws Throwable {
                    IntelHandles.bind(cl, health);
                }
            });
            initSubsystem("ReplayHandles", health, new SubsystemBinder() {
                @Override
                public void bind() throws Throwable {
                    ReplayHandles.bind(cl, health);
                }
            });

            boundClassLoader = cl;
            coreInitFailed = false;
            initialized = true;
            health.recordBridgeInit(true, "");
            if (health.hasWarnings()) {
                health.logLoudWarningIfUnhealthy();
            } else {
                TasLogger.info("EngineBridge initialized cleanly against RW 1.15 (all 6 handle registries healthy).");
            }
            return true;
        }
    }

    private interface SubsystemBinder {
        void bind() throws Throwable;
    }

    private static void initSubsystem(String name, HookHealth health, SubsystemBinder binder) {
        try {
            binder.bind();
            health.recordSubsystemHealth(name, true, "");
        } catch (Throwable t) {
            String msg = formatError(t);
            health.recordSubsystemHealth(name, false, msg);
            TasLogger.warn("Degraded bridge subsystem " + name + " (other subsystems remain active): " + msg);
        }
    }

    static String formatError(Throwable t) {
        if (t == null) {
            return "unknown error";
        }
        return t.getClass().getSimpleName() + (t.getMessage() != null ? (": " + t.getMessage()) : "");
    }

    static Class<?> loadClass(String internalName, ClassLoader cl) throws ClassNotFoundException {
        return Class.forName(Rw115Mappings.toBinaryName(internalName), false, cl);
    }

    static Class<?> optionalClass(String handleKey, String internalName, ClassLoader cl, HookHealth health) {
        try {
            return loadClass(internalName, cl);
        } catch (Throwable t) {
            if (health != null) {
                health.recordDegradedHandle(handleKey, formatError(t));
            }
            return null;
        }
    }

    static Field field(Class<?> owner, String name, Class<?> expectedType) throws NoSuchFieldException {
        Field f = owner.getDeclaredField(name);
        verifyFieldType(owner, name, f.getType(), expectedType);
        f.setAccessible(true);
        return f;
    }

    static Field arrayField(Class<?> owner, String name, Class<?> expectedComponentType) throws NoSuchFieldException {
        Field f = owner.getDeclaredField(name);
        Class<?> actual = f.getType();
        if (!actual.isArray() || !expectedComponentType.isAssignableFrom(actual.getComponentType())) {
            throw new IllegalStateException("Field array type mismatch for " + owner.getName() + "." + name
                    + ": expected " + expectedComponentType.getName() + "[], got " + actual.getName());
        }
        f.setAccessible(true);
        return f;
    }

    static Field optionalField(
            String handleKey,
            Class<?> owner,
            String name,
            Class<?> expectedType,
            HookHealth health) {
        if (owner == null) {
            return null;
        }
        try {
            return field(owner, name, expectedType);
        } catch (Throwable t) {
            if (health != null) {
                health.recordDegradedHandle(handleKey, formatError(t));
            }
            return null;
        }
    }

    static Method method(Class<?> owner, String name, Class<?> expectedReturnType, Class<?>... params)
            throws NoSuchMethodException {
        Method m = owner.getDeclaredMethod(name, params);
        verifyReturnType(owner, name, m.getReturnType(), expectedReturnType);
        m.setAccessible(true);
        return m;
    }

    static Method publicMethod(Class<?> owner, String name, Class<?> expectedReturnType, Class<?>... params)
            throws NoSuchMethodException {
        Method m = owner.getMethod(name, params);
        verifyReturnType(owner, name, m.getReturnType(), expectedReturnType);
        m.setAccessible(true);
        return m;
    }

    static Constructor<?> ctor(Class<?> owner, Class<?>... params) throws NoSuchMethodException {
        Constructor<?> c = owner.getDeclaredConstructor(params);
        c.setAccessible(true);
        return c;
    }

    static Map<String, Object> indexEnumByName(Class<?> enumClass) {
        Map<String, Object> map = new HashMap<String, Object>();
        Object[] vals = enumClass.getEnumConstants();
        if (vals != null) {
            for (Object val : vals) {
                if (val instanceof Enum) {
                    map.put(((Enum<?>) val).name(), val);
                }
            }
        }
        return map;
    }

    private static void verifyFieldType(Class<?> owner, String name, Class<?> actual, Class<?> expected) {
        if (expected == null) {
            return;
        }
        boolean ok = expected.isPrimitive() ? (actual == expected) : expected.isAssignableFrom(actual);
        if (!ok) {
            throw new IllegalStateException("Field type mismatch for " + owner.getName() + "." + name
                    + ": expected " + expected.getName() + ", got " + actual.getName());
        }
    }

    private static void verifyReturnType(Class<?> owner, String name, Class<?> actual, Class<?> expected) {
        if (expected == null) {
            return;
        }
        boolean ok = expected.isPrimitive() ? (actual == expected) : expected.isAssignableFrom(actual);
        if (!ok) {
            throw new IllegalStateException("Method return type mismatch for " + owner.getName() + "." + name
                    + ": expected " + expected.getName() + ", got " + actual.getName());
        }
    }
}
