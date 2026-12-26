package rwtas.hooks;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.util.CheckClassAdapter;
import rwtas.core.HookHealth;
import rwtas.hud.HotkeyConfig;
import rwtas.hud.HotkeyManager;
import rwtas.mappings.Rw115Mappings;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Read-only bytecode verification suite: transforms real classes directly from Steam's
 * {@code game-lib.jar} in memory and validates every output class with ASM's {@link CheckClassAdapter},
 * plus verifies {@link HotkeyManager} scan codes against {@code libs/slick.jar}.
 */
class BytecodeTransformVerificationTest {

    private static final File STEAM_RW_DIR = new File("C:\\Program Files (x86)\\Steam\\steamapps\\common\\Rusted Warfare");
    private static final File GAME_LIB_JAR = new File(STEAM_RW_DIR, "game-lib.jar");
    private static final File SLICK_JAR = new File(new File(STEAM_RW_DIR, "libs"), "slick.jar");

    @Test
    void allInstrumentedGameLibClassesPassAsmVerifierAndHookCounts() throws Exception {
        Assumptions.assumeTrue(GAME_LIB_JAR.isFile(), "Steam game-lib.jar not present; skipping live bytecode check");

        List<URL> cpUrls = new ArrayList<>();
        cpUrls.add(GAME_LIB_JAR.toURI().toURL());
        File libsDir = new File(STEAM_RW_DIR, "libs");
        File[] jars = libsDir.listFiles((d, n) -> n.endsWith(".jar"));
        if (jars != null) {
            for (File jar : jars) {
                cpUrls.add(jar.toURI().toURL());
            }
        }

        HookHealth hookHealth = new HookHealth();
        TasClassTransformer transformer = new TasClassTransformer(hookHealth);
        int verifiedClasses = 0;
        int customUnitClassesVerified = 0;
        int singleplayerStepHooks = 0;
        int simTickEnterHooks = 0;
        int simTickExitHooks = 0;
        int lockstepPathHooks = 0;
        int aiRandomHooks = 0;
        int campaignTeamResetHooks = 0;
        int cosmeticTimerHooks = 0;
        int settingsSaveGuardHooks = 0;
        int commandDispatchHooks = 0;
        int commandDispatchExitHooks = 0;

        try (URLClassLoader rwLoader = new URLClassLoader(cpUrls.toArray(new URL[0]), getClass().getClassLoader());
             JarFile jarFile = new JarFile(GAME_LIB_JAR)) {

            Enumeration<JarEntry> entries = jarFile.entries();
            while (entries.hasMoreElements()) {
                JarEntry entry = entries.nextElement();
                if (!entry.getName().endsWith(".class")) {
                    continue;
                }
                String internalName = entry.getName().substring(0, entry.getName().length() - 6);
                byte[] original = readEntry(jarFile, entry);
                byte[] transformed = transformer.transformClassBytes(rwLoader, internalName, original);
                if (transformed == null) {
                    continue;
                }

                // 1) Structural + StackMapTable / dataflow verification via ASM CheckClassAdapter
                StringWriter sw = new StringWriter();
                PrintWriter pw = new PrintWriter(sw);
                ClassReader verifyReader = new ClassReader(transformed);
                CheckClassAdapter.verify(verifyReader, rwLoader, false, pw);
                String report = sw.toString();
                assertTrue(report.isEmpty(), "ASM CheckClassAdapter reported errors for " + internalName + ":\n" + report);

                // 2) Count injected EngineHooks invocations and verify AI strictfp enforcement
                int[] counts = countHooksAndVerifyStrictFp(internalName, verifyReader);
                singleplayerStepHooks += counts[0];
                simTickEnterHooks += counts[1];
                simTickExitHooks += counts[2];
                lockstepPathHooks += counts[3];
                aiRandomHooks += counts[4];
                campaignTeamResetHooks += counts[5];
                cosmeticTimerHooks += counts[6];
                settingsSaveGuardHooks += counts[7];
                commandDispatchHooks += counts[8];
                commandDispatchExitHooks += counts[9];
                if (internalName.startsWith(Rw115Mappings.PACKAGE_CUSTOM_UNITS_PREFIX)) {
                    customUnitClassesVerified++;
                }
                verifiedClasses++;
            }
        }

        assertTrue(verifiedClasses >= 311,
                "Expected >= 311 transformed classes (core + AI + custom units), got " + verifiedClasses);
        assertTrue(customUnitClassesVerified >= 300,
                "Expected >= 300 custom-unit classes strictfp-instrumented, got " + customUnitClassesVerified);
        assertEquals(customUnitClassesVerified, hookHealth.getCustomUnitClassesTransformed());
        assertEquals(1, singleplayerStepHooks, "GameLogic frame update must rewrite exactly 1 singleplayer step call");
        assertEquals(1, simTickEnterHooks, "GameLogic sim tick must have exactly 1 onSimTickEnter call");
        assertTrue(simTickExitHooks >= 2, "GameLogic sim tick must have onSimTickExit on normal return + catch handler");
        assertEquals(2, lockstepPathHooks, "PathEngine + PathRequest must rewrite exactly 2 replay-active checks");
        assertTrue(aiRandomHooks >= 60, "AI package must rewrite all Math.random, Random.nextInt, and CommonUtils RNG sites (got " + aiRandomHooks + ")");
        assertEquals(1, campaignTeamResetHooks, "GameLogic level load must inject exactly 1 onBeforeCampaignTeamsInit call");
        assertEquals(2, cosmeticTimerHooks, "Projectile write stream must canonicalize exactly 2 render-gated cosmetic timer fields");
        assertEquals(1, settingsSaveGuardHooks, "SettingsEngine.saveToFileSystem must inject exactly 1 read-only guard");
        assertEquals(1, commandDispatchHooks, "CommandController dispatch must inject exactly 1 onCommandControllerDispatch hook");
        assertEquals(1, commandDispatchExitHooks, "CommandController dispatch must inject exactly 1 onCommandControllerDispatchExit hook");
        assertTrue(hookHealth.isHealthy(), "HookHealth must report healthy on real RW 1.15 game-lib.jar, warnings=" + hookHealth.evaluateWarnings());
    }

    @Test
    void hotkeyScanCodesMatchSlick2dInputConstants() throws Exception {
        Assumptions.assumeTrue(SLICK_JAR.isFile(), "Steam slick.jar not present; skipping keycode check");

        URL[] urls = buildGameClasspathUrls();
        try (URLClassLoader loader = new URLClassLoader(urls, getClass().getClassLoader())) {
            Class<?> inputClass = Class.forName("org.newdawn.slick.Input", false, loader);
            assertEquals(inputClass.getField("KEY_BACK").getInt(null), HotkeyManager.KEY_BACK);
            assertEquals(inputClass.getField("KEY_LBRACKET").getInt(null), HotkeyManager.KEY_LBRACKET);
            assertEquals(inputClass.getField("KEY_RBRACKET").getInt(null), HotkeyManager.KEY_RBRACKET);
            assertEquals(inputClass.getField("KEY_LSHIFT").getInt(null), HotkeyManager.KEY_LSHIFT);
            assertEquals(inputClass.getField("KEY_BACKSLASH").getInt(null), HotkeyManager.KEY_BACKSLASH);
            assertEquals(inputClass.getField("KEY_COMMA").getInt(null), HotkeyManager.KEY_COMMA);
            assertEquals(inputClass.getField("KEY_PERIOD").getInt(null), HotkeyManager.KEY_PERIOD);
            assertEquals(inputClass.getField("KEY_SLASH").getInt(null), HotkeyManager.KEY_SLASH);
            assertEquals(inputClass.getField("KEY_RSHIFT").getInt(null), HotkeyManager.KEY_RSHIFT);
            assertEquals(inputClass.getField("KEY_F1").getInt(null), HotkeyManager.KEY_F1);
            assertEquals(inputClass.getField("KEY_F2").getInt(null), HotkeyManager.KEY_F2);
            assertEquals(inputClass.getField("KEY_F3").getInt(null), HotkeyManager.KEY_F3);
            assertEquals(inputClass.getField("KEY_F4").getInt(null), HotkeyManager.KEY_F4);
            assertEquals(inputClass.getField("KEY_F5").getInt(null), HotkeyManager.KEY_F5);
            assertEquals(inputClass.getField("KEY_F6").getInt(null), HotkeyManager.KEY_F6);
            assertEquals(inputClass.getField("KEY_F7").getInt(null), HotkeyManager.KEY_F7);
            assertEquals(inputClass.getField("KEY_F8").getInt(null), HotkeyManager.KEY_F8);
            assertEquals(inputClass.getField("KEY_F9").getInt(null), HotkeyManager.KEY_F9);
            assertEquals(inputClass.getField("KEY_F10").getInt(null), HotkeyManager.KEY_F10);
            assertEquals(inputClass.getField("KEY_F11").getInt(null), HotkeyManager.KEY_F11);
            assertEquals(inputClass.getField("KEY_F12").getInt(null), HotkeyManager.KEY_F12);
            assertEquals(inputClass.getField("KEY_PAUSE").getInt(null), HotkeyManager.KEY_PAUSE);
            assertEquals(inputClass.getField("KEY_INSERT").getInt(null), HotkeyManager.KEY_INSERT);
            assertEquals(inputClass.getField("KEY_DELETE").getInt(null), HotkeyManager.KEY_DELETE);
            for (java.util.Map.Entry<String, Integer> e : HotkeyConfig.getKnownKeyNames().entrySet()) {
                if ("NONE".equals(e.getKey())) {
                    assertEquals(0, e.getValue().intValue());
                } else {
                    assertEquals(
                            inputClass.getField("KEY_" + e.getKey()).getInt(null),
                            e.getValue().intValue(),
                            "Mismatch for HotkeyConfig key name: " + e.getKey());
                }
            }

            Class<?> gfxClass = Class.forName("org.newdawn.slick.Graphics", false, loader);
            Class<?> fontClass = Class.forName("org.newdawn.slick.Font", false, loader);
            assertNotNull(gfxClass.getMethod("getFont"));
            assertNotNull(gfxClass.getMethod("setFont", fontClass));
            assertNotNull(gfxClass.getMethod("resetFont"));
            assertNotNull(fontClass.getMethod("getWidth", String.class));
            assertNotNull(fontClass.getMethod("getHeight", String.class));
            assertNotNull(fontClass.getMethod("getLineHeight"));
        }
    }

    @Test
    void engineBridgeBindsAllMappingsAgainstRealGameLib() throws Exception {
        Assumptions.assumeTrue(GAME_LIB_JAR.isFile(), "Steam game-lib.jar not present; skipping bridge binding check");

        URL[] urls = buildGameClasspathUrls();
        try (URLClassLoader loader = new URLClassLoader(urls, getClass().getClassLoader())) {
            assertTrue(rwtas.bridge.EngineBridge.ensureInitialized(loader),
                    "EngineBridge failed to resolve one or more Rw115Mappings symbols against game-lib.jar");

            String[] registries = new String[]{
                    "rwtas.bridge.CoreHandles",
                    "rwtas.bridge.CommandHandles",
                    "rwtas.bridge.SidecarHandles",
                    "rwtas.bridge.TelemetryHandles",
                    "rwtas.bridge.IntelHandles",
                    "rwtas.bridge.ReplayHandles"
            };
            Class<?> cmdCtrlClass = Class.forName(Rw115Mappings.CLASS_CMD_CONTROLLER.replace('/', '.'), false, loader);
            Class<?> netEngineClass = Class.forName(Rw115Mappings.CLASS_NET_ENGINE.replace('/', '.'), false, loader);
            int checkedHandles = 0;

            for (String regName : registries) {
                Class<?> handlesClass = Class.forName(regName);
                java.lang.reflect.Method isReadyMethod = handlesClass.getDeclaredMethod("isReady");
                isReadyMethod.setAccessible(true);
                assertEquals(Boolean.TRUE, isReadyMethod.invoke(null), regName + ".isReady() must be true");

                for (java.lang.reflect.Field f : handlesClass.getDeclaredFields()) {
                    if (!java.lang.reflect.Modifier.isStatic(f.getModifiers())) {
                        continue;
                    }
                    Class<?> ft = f.getType();
                    if (ft == Class.class
                            || ft == java.lang.reflect.Field.class
                            || ft == java.lang.reflect.Method.class
                            || ft == java.lang.reflect.Constructor.class
                            || ft == java.lang.invoke.MethodHandle.class) {
                        f.setAccessible(true);
                        Object bound = f.get(null);
                        assertNotNull(
                                bound,
                                regName + "." + f.getName() + " was left null after ensureInitialized(game-lib.jar)");
                        // Anti-abuse invariant: NEVER bind MP outgoing/incoming command queue or packet-send methods
                        if (bound instanceof java.lang.reflect.Field) {
                            java.lang.reflect.Field rwField = (java.lang.reflect.Field) bound;
                            if (rwField.getDeclaringClass().equals(cmdCtrlClass)) {
                                assertNotEquals("d", rwField.getName(),
                                        "Bound field must NEVER target CommandController.d (MP outgoing queue)");
                                assertNotEquals("c", rwField.getName(),
                                        "Bound field must NEVER target CommandController.c (MP incoming queue)");
                            }
                        } else if (bound instanceof java.lang.reflect.Method) {
                            java.lang.reflect.Method rwMethod = (java.lang.reflect.Method) bound;
                            if (rwMethod.getDeclaringClass().equals(cmdCtrlClass)) {
                                assertNotEquals("e", rwMethod.getName(),
                                        "Bound method must NEVER target CommandController.e (MP dispatch)");
                            }
                            if (rwMethod.getDeclaringClass().equals(netEngineClass)) {
                                assertTrue(
                                        Rw115Mappings.METHOD_NET_STEP_RATE.equals(rwMethod.getName())
                                                || Rw115Mappings.METHOD_NET_SET_STEP_RATE.equals(rwMethod.getName()),
                                        "Bound NetworkEngine method must only be step-rate control, got "
                                                + rwMethod.getName());
                            }
                        }
                        checkedHandles++;
                    }
                }
            }
            assertTrue(checkedHandles >= 320,
                    "Expected >= 320 bound subsystem handle symbols across all 6 registries, got " + checkedHandles);
            assertTrue(HookHealth.global().isHealthy(),
                    "HookHealth.global() must report healthy with zero degraded handles on real RW 1.15 game-lib.jar: "
                            + HookHealth.global().evaluateWarnings());
        }
    }

    private static URL[] buildGameClasspathUrls() throws Exception {
        List<URL> cpUrls = new ArrayList<>();
        cpUrls.add(GAME_LIB_JAR.toURI().toURL());
        File libsDir = new File(STEAM_RW_DIR, "libs");
        File[] jars = libsDir.listFiles((d, n) -> n.endsWith(".jar"));
        if (jars != null) {
            for (File jar : jars) {
                cpUrls.add(jar.toURI().toURL());
            }
        }
        return cpUrls.toArray(new URL[0]);
    }

    private static int[] countHooksAndVerifyStrictFp(final String internalName, ClassReader cr) {
        final int[] counts = new int[10];
        final boolean isStrictFpPackage = internalName.startsWith(Rw115Mappings.PACKAGE_AI_PREFIX)
                || internalName.startsWith(Rw115Mappings.PACKAGE_CUSTOM_UNITS_PREFIX);

        cr.accept(new ClassVisitor(Opcodes.ASM9) {
            @Override
            public MethodVisitor visitMethod(int access, String name, String desc, String sig, String[] ex) {
                if (isStrictFpPackage && (access & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE)) == 0) {
                    assertNotEquals(0, access & Opcodes.ACC_STRICT,
                            "Expected ACC_STRICT on AI/custom-unit method " + internalName + "." + name + desc);
                }
                return new MethodVisitor(Opcodes.ASM9) {
                    @Override
                    public void visitMethodInsn(int opcode, String owner, String mName, String mDesc, boolean isIface) {
                        if ("rwtas/hooks/EngineHooks".equals(owner)) {
                            if ("onSingleplayerFrameStep".equals(mName)) {
                                counts[0]++;
                            } else if ("onSimTickEnter".equals(mName)) {
                                counts[1]++;
                            } else if ("onSimTickExit".equals(mName)) {
                                counts[2]++;
                            } else if ("isLockstepPathingActive".equals(mName)) {
                                counts[3]++;
                            } else if ("deterministicMathRandom".equals(mName)
                                    || "deterministicRandomNextInt".equals(mName)
                                    || "aiRngFloatRange".equals(mName)
                                    || "aiRngIntMax".equals(mName)
                                    || "aiRngIntRangeInclusive".equals(mName)) {
                                counts[4]++;
                            } else if ("onBeforeCampaignTeamsInit".equals(mName)) {
                                counts[5]++;
                            } else if ("canonicalizeCosmeticTimer".equals(mName)) {
                                counts[6]++;
                            } else if ("shouldSuppressSettingsSave".equals(mName)) {
                                counts[7]++;
                            } else if ("onCommandControllerDispatch".equals(mName)) {
                                counts[8]++;
                            } else if ("onCommandControllerDispatchExit".equals(mName)) {
                                counts[9]++;
                            }
                        }
                    }
                };
            }
        }, 0);
        return counts;
    }

    private static byte[] readEntry(JarFile jar, JarEntry entry) throws Exception {
        try (InputStream in = jar.getInputStream(entry);
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) != -1) {
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        }
    }
}
