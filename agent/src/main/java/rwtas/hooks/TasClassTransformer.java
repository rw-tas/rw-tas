package rwtas.hooks;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import rwtas.core.HookHealth;
import rwtas.core.TasLogger;
import rwtas.mappings.Rw115Mappings;

import java.lang.instrument.ClassFileTransformer;
import java.security.ProtectionDomain;

/**
 * ASM bytecode transformer that installs RW-TAS hooks cleanly at class-load time
 * without modifying any file on disk.
 *
 * <p>All RW class, field, and method identifiers are sourced strictly from {@link Rw115Mappings}.</p>
 */
public final class TasClassTransformer implements ClassFileTransformer {

    private static final int ASM_API = Opcodes.ASM9;
    private static final String HOOKS_OWNER = "rwtas/hooks/EngineHooks";

    private final HookHealth hookHealth;

    public TasClassTransformer() {
        this(HookHealth.global());
    }

    public TasClassTransformer(HookHealth hookHealth) {
        this.hookHealth = hookHealth != null ? hookHealth : HookHealth.global();
    }

    @Override
    public byte[] transform(
            ClassLoader loader,
            String className,
            Class<?> classBeingRedefined,
            ProtectionDomain protectionDomain,
            byte[] classfileBuffer) {
        if (className == null || classfileBuffer == null) {
            return null;
        }
        try {
            return transformClassBytes(loader, className, classfileBuffer);
        } catch (Throwable t) {
            hookHealth.recordTransformError(className, t);
            hookHealth.logLoudWarningIfUnhealthy();
            TasLogger.error("ASM transformation failed for " + className + " — leaving original bytecode intact", t);
            return null;
        }
    }

    /**
     * Pure transformation entry point also exercised directly by JUnit bytecode verification tests.
     *
     * @return transformed class bytes, or {@code null} if {@code className} is not targeted
     */
    public byte[] transformClassBytes(ClassLoader loader, String className, byte[] originalBytes) {
        if (Rw115Mappings.CLASS_GAME_LOGIC.equals(className)) {
            return transformGameLogic(loader, originalBytes);
        }
        if (Rw115Mappings.CLASS_SLICK_GAME.equals(className)) {
            return transformSlickGame(loader, originalBytes);
        }
        if (Rw115Mappings.CLASS_CMD_CONTROLLER.equals(className)) {
            return transformCommandController(loader, originalBytes);
        }
        if (Rw115Mappings.CLASS_PATH_ENGINE.equals(className)) {
            return transformPathEngine(loader, originalBytes);
        }
        if (Rw115Mappings.CLASS_PATH_REQUEST.equals(className)) {
            return transformPathRequest(loader, originalBytes);
        }
        if (Rw115Mappings.CLASS_GAME_SAVER.equals(className)) {
            return transformGameSaver(loader, originalBytes);
        }
        if (Rw115Mappings.CLASS_SETTINGS_ENGINE.equals(className)) {
            return transformSettingsEngine(loader, originalBytes);
        }
        if (Rw115Mappings.CLASS_PROJECTILE.equals(className)) {
            return transformProjectile(loader, originalBytes);
        }
        if (className.startsWith(Rw115Mappings.PACKAGE_AI_PREFIX)) {
            return transformAiClass(loader, className, originalBytes);
        }
        if (className.startsWith(Rw115Mappings.PACKAGE_CUSTOM_UNITS_PREFIX)) {
            return transformCustomUnitClass(loader, className, originalBytes);
        }
        return null;
    }

    // -------------------------------------------------------------------------
    // 1. GameLogic (Tick Gate, Sim Tick Scope, Level Load)
    // -------------------------------------------------------------------------
    private byte[] transformGameLogic(ClassLoader loader, byte[] originalBytes) {
        ClassReader cr = new ClassReader(originalBytes);
        ClassWriter cw = new SafeClassWriter(cr, ClassWriter.COMPUTE_FRAMES, loader);
        final int[] singleplayerHooks = new int[]{0};
        final int[] simTickHooks = new int[]{0};
        final int[] loadLevelHooks = new int[]{0};
        final int[] campaignTeamResetHooks = new int[]{0};

        ClassVisitor cv = new ClassVisitor(ASM_API, cw) {
            @Override
            public MethodVisitor visitMethod(int access, String name, String desc, String sig, String[] ex) {
                MethodVisitor mv = super.visitMethod(access, name, desc, sig, ex);
                if (Rw115Mappings.METHOD_LOGIC_FRAME_UPDATE.equals(name)
                        && Rw115Mappings.DESC_LOGIC_FRAME_UPDATE.equals(desc)) {
                    return new FrameUpdateVisitor(mv, singleplayerHooks);
                }
                if (Rw115Mappings.METHOD_LOGIC_SIM_TICK.equals(name)
                        && Rw115Mappings.DESC_LOGIC_SIM_TICK.equals(desc)) {
                    simTickHooks[0]++;
                    return new SimTickScopeVisitor(mv);
                }
                if (Rw115Mappings.METHOD_LOGIC_LOAD_LEVEL.equals(name)
                        && Rw115Mappings.DESC_LOGIC_LOAD_LEVEL.equals(desc)) {
                    loadLevelHooks[0]++;
                    return new LevelLoadVisitor(mv, campaignTeamResetHooks);
                }
                return mv;
            }
        };

        cr.accept(cv, ClassReader.SKIP_FRAMES);
        hookHealth.recordHookCount("GameLogic.spStep", singleplayerHooks[0], 1);
        hookHealth.recordHookCount("GameLogic.simTick", simTickHooks[0], 1);
        hookHealth.recordHookCount("GameLogic.loadLevel", loadLevelHooks[0], 1);
        hookHealth.recordHookCount("GameLogic.teamReset", campaignTeamResetHooks[0], 1);
        if (singleplayerHooks[0] != 1) {
            TasLogger.warn("GameLogic singleplayer step hook matched " + singleplayerHooks[0] + " site(s) (expected 1)!");
        }
        if (campaignTeamResetHooks[0] != 1) {
            TasLogger.warn("GameLogic campaign team reset hook matched " + campaignTeamResetHooks[0] + " site(s) (expected 1)!");
        }
        if (hookHealth.hasWarnings()) {
            hookHealth.logLoudWarningIfUnhealthy();
        }
        TasLogger.info("Instrumented GameLogic (spStep=" + singleplayerHooks[0]
                + ", simTick=" + simTickHooks[0]
                + ", loadLevel=" + loadLevelHooks[0]
                + ", teamReset=" + campaignTeamResetHooks[0] + ").");
        return cw.toByteArray();
    }

    private static final class FrameUpdateVisitor extends MethodVisitor {
        private final int[] matchCount;
        private boolean prevWasNetStepRate;

        FrameUpdateVisitor(MethodVisitor mv, int[] matchCount) {
            super(ASM_API, mv);
            this.matchCount = matchCount;
            this.prevWasNetStepRate = false;
        }

        @Override
        public void visitMethodInsn(int opcode, String owner, String name, String desc, boolean isInterface) {
            if (opcode == Opcodes.INVOKEVIRTUAL
                    && Rw115Mappings.CLASS_NET_ENGINE.equals(owner)
                    && Rw115Mappings.METHOD_NET_STEP_RATE.equals(name)
                    && Rw115Mappings.DESC_NET_STEP_RATE.equals(desc)) {
                prevWasNetStepRate = true;
                super.visitMethodInsn(opcode, owner, name, desc, isInterface);
                return;
            }
            if (opcode == Opcodes.INVOKEVIRTUAL
                    && Rw115Mappings.CLASS_GAME_LOGIC.equals(owner)
                    && Rw115Mappings.METHOD_LOGIC_SIM_TICK.equals(name)
                    && Rw115Mappings.DESC_LOGIC_SIM_TICK.equals(desc)
                    && !prevWasNetStepRate) {
                matchCount[0]++;
                super.visitMethodInsn(
                        Opcodes.INVOKESTATIC,
                        HOOKS_OWNER,
                        "onSingleplayerFrameStep",
                        "(Ljava/lang/Object;F)V",
                        false);
                prevWasNetStepRate = false;
                return;
            }
            prevWasNetStepRate = false;
            super.visitMethodInsn(opcode, owner, name, desc, isInterface);
        }

        @Override
        public void visitInsn(int opcode) {
            prevWasNetStepRate = false;
            super.visitInsn(opcode);
        }

        @Override
        public void visitVarInsn(int opcode, int var) {
            prevWasNetStepRate = false;
            super.visitVarInsn(opcode, var);
        }

        @Override
        public void visitFieldInsn(int opcode, String owner, String name, String desc) {
            prevWasNetStepRate = false;
            super.visitFieldInsn(opcode, owner, name, desc);
        }

        @Override
        public void visitJumpInsn(int opcode, Label label) {
            prevWasNetStepRate = false;
            super.visitJumpInsn(opcode, label);
        }
    }

    private static final class SimTickScopeVisitor extends MethodVisitor {
        private final Label tryStart = new Label();
        private final Label tryEnd = new Label();
        private final Label catchHandler = new Label();

        SimTickScopeVisitor(MethodVisitor mv) {
            super(ASM_API, mv);
        }

        @Override
        public void visitCode() {
            super.visitCode();
            mv.visitVarInsn(Opcodes.ALOAD, 0);
            mv.visitVarInsn(Opcodes.FLOAD, 1);
            mv.visitMethodInsn(Opcodes.INVOKESTATIC, HOOKS_OWNER, "onSimTickEnter", "(Ljava/lang/Object;F)F", false);
            mv.visitVarInsn(Opcodes.FSTORE, 1);
            mv.visitLabel(tryStart);
        }

        @Override
        public void visitInsn(int opcode) {
            if (opcode == Opcodes.RETURN) {
                mv.visitVarInsn(Opcodes.ALOAD, 0);
                mv.visitMethodInsn(Opcodes.INVOKESTATIC, HOOKS_OWNER, "onSimTickExit", "(Ljava/lang/Object;)V", false);
            }
            super.visitInsn(opcode);
        }

        @Override
        public void visitMaxs(int maxStack, int maxLocals) {
            mv.visitLabel(tryEnd);
            mv.visitLabel(catchHandler);
            mv.visitVarInsn(Opcodes.ALOAD, 0);
            mv.visitMethodInsn(Opcodes.INVOKESTATIC, HOOKS_OWNER, "onSimTickExit", "(Ljava/lang/Object;)V", false);
            mv.visitInsn(Opcodes.ATHROW);
            mv.visitTryCatchBlock(tryStart, tryEnd, catchHandler, null);
            super.visitMaxs(maxStack, maxLocals);
        }
    }

    private static final class LevelLoadVisitor extends MethodVisitor {
        private final int[] campaignTeamResetCount;

        LevelLoadVisitor(MethodVisitor mv, int[] campaignTeamResetCount) {
            super(ASM_API, mv);
            this.campaignTeamResetCount = campaignTeamResetCount;
        }

        @Override
        public void visitTypeInsn(int opcode, String type) {
            if (opcode == Opcodes.NEW && Rw115Mappings.CLASS_PLAYER_TEAM.equals(type)) {
                campaignTeamResetCount[0]++;
                mv.visitVarInsn(Opcodes.ALOAD, 0);
                mv.visitMethodInsn(
                        Opcodes.INVOKESTATIC,
                        HOOKS_OWNER,
                        "onBeforeCampaignTeamsInit",
                        "(Ljava/lang/Object;)V",
                        false);
            }
            super.visitTypeInsn(opcode, type);
        }

        @Override
        public void visitInsn(int opcode) {
            if (opcode == Opcodes.RETURN) {
                mv.visitVarInsn(Opcodes.ALOAD, 0);
                mv.visitVarInsn(Opcodes.ILOAD, 1);
                mv.visitVarInsn(Opcodes.ILOAD, 2);
                mv.visitMethodInsn(Opcodes.INVOKESTATIC, HOOKS_OWNER, "onLevelLoaded", "(Ljava/lang/Object;ZZ)V", false);
            }
            super.visitInsn(opcode);
        }
    }

    // -------------------------------------------------------------------------
    // 2. SlickGame (TAS Hotkey Capture & HUD Overlay)
    // -------------------------------------------------------------------------
    private byte[] transformSlickGame(ClassLoader loader, byte[] originalBytes) {
        ClassReader cr = new ClassReader(originalBytes);
        ClassWriter cw = new SafeClassWriter(cr, ClassWriter.COMPUTE_FRAMES, loader);
        final int[] keyPressedHooks = new int[]{0};
        final int[] keyReleasedHooks = new int[]{0};
        final int[] renderHooks = new int[]{0};

        ClassVisitor cv = new ClassVisitor(ASM_API, cw) {
            @Override
            public MethodVisitor visitMethod(int access, String name, String desc, String sig, String[] ex) {
                MethodVisitor mv = super.visitMethod(access, name, desc, sig, ex);
                if (Rw115Mappings.METHOD_SLICK_KEY_PRESSED.equals(name)
                        && Rw115Mappings.DESC_SLICK_KEY_PRESSED.equals(desc)) {
                    keyPressedHooks[0]++;
                    return new KeyInterceptVisitor(mv, "onKeyPressed");
                }
                if (Rw115Mappings.METHOD_SLICK_KEY_RELEASED.equals(name)
                        && Rw115Mappings.DESC_SLICK_KEY_RELEASED.equals(desc)) {
                    keyReleasedHooks[0]++;
                    return new KeyInterceptVisitor(mv, "onKeyReleased");
                }
                if (Rw115Mappings.METHOD_SLICK_RENDER.equals(name)
                        && Rw115Mappings.DESC_SLICK_RENDER.equals(desc)) {
                    renderHooks[0]++;
                    return new RenderOverlayVisitor(mv);
                }
                return mv;
            }
        };

        cr.accept(cv, ClassReader.SKIP_FRAMES);
        hookHealth.recordHookCount("SlickGame.keyPressed", keyPressedHooks[0], 1);
        hookHealth.recordHookCount("SlickGame.keyReleased", keyReleasedHooks[0], 1);
        hookHealth.recordHookCount("SlickGame.render", renderHooks[0], 1);
        if (hookHealth.hasWarnings()) {
            hookHealth.logLoudWarningIfUnhealthy();
        }
        TasLogger.info("Instrumented SlickGame (hotkeys + HUD overlay).");
        return cw.toByteArray();
    }

    // -------------------------------------------------------------------------
    // 2b. CommandController (Hook 2: Command Recording, Staging & Injection)
    // -------------------------------------------------------------------------
    private byte[] transformCommandController(ClassLoader loader, byte[] originalBytes) {
        ClassReader cr = new ClassReader(originalBytes);
        ClassWriter cw = new SafeClassWriter(cr, ClassWriter.COMPUTE_FRAMES, loader);
        final int[] sites = new int[]{0};

        ClassVisitor cv = new ClassVisitor(ASM_API, cw) {
            @Override
            public MethodVisitor visitMethod(int access, String name, String desc, String sig, String[] ex) {
                MethodVisitor mv = super.visitMethod(access, name, desc, sig, ex);
                if (Rw115Mappings.METHOD_CMD_DISPATCH_SP.equals(name)
                        && Rw115Mappings.DESC_CMD_DISPATCH_SP.equals(desc)) {
                    sites[0]++;
                    return new MethodVisitor(ASM_API, mv) {
                        @Override
                        public void visitCode() {
                            super.visitCode();
                            mv.visitVarInsn(Opcodes.ALOAD, 0);
                            mv.visitMethodInsn(
                                    Opcodes.INVOKESTATIC,
                                    HOOKS_OWNER,
                                    "onCommandControllerDispatch",
                                    "(Ljava/lang/Object;)V",
                                    false);
                        }

                        @Override
                        public void visitInsn(int opcode) {
                            if (opcode == Opcodes.RETURN) {
                                mv.visitVarInsn(Opcodes.ALOAD, 0);
                                mv.visitMethodInsn(
                                        Opcodes.INVOKESTATIC,
                                        HOOKS_OWNER,
                                        "onCommandControllerDispatchExit",
                                        "(Ljava/lang/Object;)V",
                                        false);
                            }
                            super.visitInsn(opcode);
                        }
                    };
                }
                return mv;
            }
        };

        cr.accept(cv, ClassReader.SKIP_FRAMES);
        hookHealth.recordHookCount("CommandController.dispatchSp", sites[0], 1);
        if (sites[0] != 1) {
            TasLogger.warn("CommandController dispatch hook matched " + sites[0] + " site(s) (expected 1)!");
            hookHealth.logLoudWarningIfUnhealthy();
        }
        TasLogger.info("Instrumented CommandController singleplayer dispatch hook (sites=" + sites[0] + ").");
        return cw.toByteArray();
    }

    private static final class KeyInterceptVisitor extends MethodVisitor {
        private final String hookMethod;

        KeyInterceptVisitor(MethodVisitor mv, String hookMethod) {
            super(ASM_API, mv);
            this.hookMethod = hookMethod;
        }

        @Override
        public void visitCode() {
            super.visitCode();
            Label continueOriginal = new Label();
            mv.visitVarInsn(Opcodes.ALOAD, 0);
            mv.visitVarInsn(Opcodes.ILOAD, 1);
            mv.visitVarInsn(Opcodes.ILOAD, 2);
            mv.visitMethodInsn(Opcodes.INVOKESTATIC, HOOKS_OWNER, hookMethod, "(Ljava/lang/Object;IC)Z", false);
            mv.visitJumpInsn(Opcodes.IFEQ, continueOriginal);
            mv.visitInsn(Opcodes.RETURN);
            mv.visitLabel(continueOriginal);
        }
    }

    private static final class RenderOverlayVisitor extends MethodVisitor {
        RenderOverlayVisitor(MethodVisitor mv) {
            super(ASM_API, mv);
        }

        @Override
        public void visitInsn(int opcode) {
            if (opcode == Opcodes.RETURN) {
                mv.visitVarInsn(Opcodes.ALOAD, 0);
                mv.visitVarInsn(Opcodes.ALOAD, 1);
                mv.visitVarInsn(Opcodes.ALOAD, 2);
                mv.visitMethodInsn(
                        Opcodes.INVOKESTATIC,
                        HOOKS_OWNER,
                        "onSlickRenderOverlay",
                        "(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;)V",
                        false);
            }
            super.visitInsn(opcode);
        }
    }

    // -------------------------------------------------------------------------
    // 3. PathEngine & PathRequest (Lockstep Path Gating in Singleplayer TAS)
    // -------------------------------------------------------------------------
    private byte[] transformPathEngine(ClassLoader loader, byte[] originalBytes) {
        return rewriteReplayActiveCheck(
                loader,
                originalBytes,
                Rw115Mappings.METHOD_PATH_SUBMIT,
                Rw115Mappings.DESC_PATH_SUBMIT,
                "PathEngine");
    }

    private byte[] transformPathRequest(ClassLoader loader, byte[] originalBytes) {
        return rewriteReplayActiveCheck(
                loader,
                originalBytes,
                Rw115Mappings.METHOD_PATH_GET_RESULT,
                Rw115Mappings.DESC_PATH_GET_RESULT,
                "PathRequest");
    }

    private byte[] rewriteReplayActiveCheck(
            ClassLoader loader,
            byte[] originalBytes,
            final String targetMethod,
            final String targetDesc,
            String label) {
        ClassReader cr = new ClassReader(originalBytes);
        ClassWriter cw = new SafeClassWriter(cr, ClassWriter.COMPUTE_MAXS, loader);
        final int[] count = new int[]{0};

        ClassVisitor cv = new ClassVisitor(ASM_API, cw) {
            @Override
            public MethodVisitor visitMethod(int access, String name, String desc, String sig, String[] ex) {
                MethodVisitor mv = super.visitMethod(access, name, desc, sig, ex);
                if (targetMethod.equals(name) && targetDesc.equals(desc)) {
                    return new MethodVisitor(ASM_API, mv) {
                        @Override
                        public void visitMethodInsn(int opcode, String owner, String mName, String mDesc, boolean isIface) {
                            if (opcode == Opcodes.INVOKEVIRTUAL
                                    && Rw115Mappings.CLASS_REPLAY_ENGINE.equals(owner)
                                    && Rw115Mappings.METHOD_REPLAY_IS_ACTIVE.equals(mName)
                                    && Rw115Mappings.DESC_REPLAY_IS_ACTIVE.equals(mDesc)) {
                                count[0]++;
                                super.visitMethodInsn(
                                        Opcodes.INVOKESTATIC,
                                        HOOKS_OWNER,
                                        "isLockstepPathingActive",
                                        "(Ljava/lang/Object;)Z",
                                        false);
                                return;
                            }
                            super.visitMethodInsn(opcode, owner, mName, mDesc, isIface);
                        }
                    };
                }
                return mv;
            }
        };

        cr.accept(cv, 0);
        hookHealth.recordHookCount(label + ".lockstepPath", count[0], 1);
        if (count[0] != 1) {
            hookHealth.logLoudWarningIfUnhealthy();
        }
        TasLogger.info("Instrumented " + label + " lockstep path gate (sites=" + count[0] + ").");
        return cw.toByteArray();
    }

    // -------------------------------------------------------------------------
    // 4. AI Package (Isolated Deterministic AI RNG + strictfp)
    // -------------------------------------------------------------------------
    // Note: CommonUtils is NOT hooked globally because cosmetic particles (trees, smoke,
    // ambient effects gated by render-frame on-screen checks) call CommonUtils inside
    // GameLogic's simulation tick. Rewriting RNG strictly at AI call sites guarantees zero
    // cross-talk between FPS/camera/particles and AI simulation RNG.
    private byte[] transformAiClass(ClassLoader loader, final String className, byte[] originalBytes) {
        ClassReader cr = new ClassReader(originalBytes);
        ClassWriter cw = new SafeClassWriter(cr, ClassWriter.COMPUTE_MAXS, loader);
        final int[] rngSites = new int[]{0};

        ClassVisitor cv = new ClassVisitor(ASM_API, cw) {
            @Override
            public MethodVisitor visitMethod(int access, String name, String desc, String sig, String[] ex) {
                // Enforce strictfp on concrete AI methods for 32-bit x87 / 64-bit SSE2 parity.
                int patchedAccess = access;
                if ((access & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE)) == 0) {
                    patchedAccess = access | Opcodes.ACC_STRICT;
                }
                MethodVisitor mv = super.visitMethod(patchedAccess, name, desc, sig, ex);
                return new MethodVisitor(ASM_API, mv) {
                    @Override
                    public void visitMethodInsn(int opcode, String owner, String mName, String mDesc, boolean isIface) {
                        if (opcode == Opcodes.INVOKESTATIC && Rw115Mappings.CLASS_COMMON_UTILS.equals(owner)) {
                            if ((Rw115Mappings.METHOD_RAND_FLOAT_1.equals(mName) || Rw115Mappings.METHOD_RAND_FLOAT_2.equals(mName))
                                    && Rw115Mappings.DESC_RAND_FLOAT_RANGE.equals(mDesc)) {
                                rngSites[0]++;
                                super.visitMethodInsn(Opcodes.INVOKESTATIC, HOOKS_OWNER, "aiRngFloatRange", "(FF)F", false);
                                return;
                            }
                            if (Rw115Mappings.METHOD_RAND_INT_MAX.equals(mName)
                                    && Rw115Mappings.DESC_RAND_INT_MAX.equals(mDesc)) {
                                rngSites[0]++;
                                super.visitMethodInsn(Opcodes.INVOKESTATIC, HOOKS_OWNER, "aiRngIntMax", "(I)I", false);
                                return;
                            }
                            if (Rw115Mappings.METHOD_RAND_INT_RANGE.equals(mName)
                                    && Rw115Mappings.DESC_RAND_INT_RANGE.equals(mDesc)) {
                                rngSites[0]++;
                                super.visitMethodInsn(Opcodes.INVOKESTATIC, HOOKS_OWNER, "aiRngIntRangeInclusive", "(II)I", false);
                                return;
                            }
                        }
                        if (opcode == Opcodes.INVOKESTATIC
                                && "java/lang/Math".equals(owner)
                                && "random".equals(mName)
                                && "()D".equals(mDesc)) {
                            rngSites[0]++;
                            super.visitMethodInsn(Opcodes.INVOKESTATIC, HOOKS_OWNER, "deterministicMathRandom", "()D", false);
                            return;
                        }
                        if (opcode == Opcodes.INVOKEVIRTUAL
                                && "java/util/Random".equals(owner)
                                && "nextInt".equals(mName)
                                && "(I)I".equals(mDesc)) {
                            rngSites[0]++;
                            super.visitMethodInsn(
                                    Opcodes.INVOKESTATIC,
                                    HOOKS_OWNER,
                                    "deterministicRandomNextInt",
                                    "(Ljava/util/Random;I)I",
                                    false);
                            return;
                        }
                        if (opcode == Opcodes.INVOKESTATIC
                                && "java/util/Collections".equals(owner)
                                && "shuffle".equals(mName)
                                && "(Ljava/util/List;)V".equals(mDesc)) {
                            rngSites[0]++;
                            super.visitMethodInsn(
                                    Opcodes.INVOKESTATIC,
                                    HOOKS_OWNER,
                                    "deterministicShuffle",
                                    "(Ljava/util/List;)V",
                                    false);
                            return;
                        }
                        super.visitMethodInsn(opcode, owner, mName, mDesc, isIface);
                    }
                };
            }
        };

        cr.accept(cv, 0);
        hookHealth.recordAiClass(rngSites[0]);
        if (rngSites[0] > 0) {
            TasLogger.info("Instrumented AI class " + className + " (strictfp + " + rngSites[0] + " RNG site(s)).");
        }
        return cw.toByteArray();
    }

    // -------------------------------------------------------------------------
    // 4b. Custom Units Package (strictfp Enforcement for 32-bit x87 / 64-bit SSE2 Parity)
    // -------------------------------------------------------------------------
    private byte[] transformCustomUnitClass(ClassLoader loader, final String className, byte[] originalBytes) {
        ClassReader cr = new ClassReader(originalBytes);
        ClassWriter cw = new SafeClassWriter(cr, 0, loader);

        ClassVisitor cv = new ClassVisitor(ASM_API, cw) {
            @Override
            public MethodVisitor visitMethod(int access, String name, String desc, String sig, String[] ex) {
                int patchedAccess = access;
                if ((access & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE)) == 0) {
                    patchedAccess = access | Opcodes.ACC_STRICT;
                }
                return super.visitMethod(patchedAccess, name, desc, sig, ex);
            }
        };

        cr.accept(cv, 0);
        hookHealth.recordCustomUnitClass();
        return cw.toByteArray();
    }

    // -------------------------------------------------------------------------
    // 5. GameSaver (Optional Autosave Suppression in TAS Mode)
    // -------------------------------------------------------------------------
    private byte[] transformGameSaver(ClassLoader loader, byte[] originalBytes) {
        ClassReader cr = new ClassReader(originalBytes);
        ClassWriter cw = new SafeClassWriter(cr, ClassWriter.COMPUTE_FRAMES, loader);
        final int[] sites = new int[]{0};

        ClassVisitor cv = new ClassVisitor(ASM_API, cw) {
            @Override
            public MethodVisitor visitMethod(int access, String name, String desc, String sig, String[] ex) {
                MethodVisitor mv = super.visitMethod(access, name, desc, sig, ex);
                if (Rw115Mappings.METHOD_SAVER_AUTOSAVE_TICK.equals(name)
                        && Rw115Mappings.DESC_SAVER_AUTOSAVE_TICK.equals(desc)) {
                    sites[0]++;
                    return new MethodVisitor(ASM_API, mv) {
                        @Override
                        public void visitCode() {
                            super.visitCode();
                            Label runOriginal = new Label();
                            mv.visitMethodInsn(Opcodes.INVOKESTATIC, HOOKS_OWNER, "shouldSuppressAutosave", "()Z", false);
                            mv.visitJumpInsn(Opcodes.IFEQ, runOriginal);
                            mv.visitInsn(Opcodes.RETURN);
                            mv.visitLabel(runOriginal);
                        }
                    };
                }
                return mv;
            }
        };

        cr.accept(cv, ClassReader.SKIP_FRAMES);
        hookHealth.recordHookCount("GameSaver.autosave", sites[0], 1);
        if (sites[0] != 1) {
            hookHealth.logLoudWarningIfUnhealthy();
        }
        TasLogger.info("Instrumented GameSaver autosave suppression hook.");
        return cw.toByteArray();
    }

    // -------------------------------------------------------------------------
    // 5b. SettingsEngine (Suppress preferences.ini Writes & Optional Windowed Override)
    // -------------------------------------------------------------------------
    private byte[] transformSettingsEngine(ClassLoader loader, byte[] originalBytes) {
        ClassReader cr = new ClassReader(originalBytes);
        ClassWriter cw = new SafeClassWriter(cr, ClassWriter.COMPUTE_FRAMES, loader);
        final int[] saveSites = new int[]{0};
        final int[] loadSites = new int[]{0};

        ClassVisitor cv = new ClassVisitor(ASM_API, cw) {
            @Override
            public MethodVisitor visitMethod(int access, String name, String desc, String sig, String[] ex) {
                MethodVisitor mv = super.visitMethod(access, name, desc, sig, ex);
                if (Rw115Mappings.METHOD_SETTINGS_SAVE_TO_FS.equals(name)
                        && Rw115Mappings.DESC_SETTINGS_SAVE_TO_FS.equals(desc)) {
                    saveSites[0]++;
                    return new MethodVisitor(ASM_API, mv) {
                        @Override
                        public void visitCode() {
                            super.visitCode();
                            Label runOriginal = new Label();
                            mv.visitMethodInsn(Opcodes.INVOKESTATIC, HOOKS_OWNER, "shouldSuppressSettingsSave", "()Z", false);
                            mv.visitJumpInsn(Opcodes.IFEQ, runOriginal);
                            mv.visitInsn(Opcodes.ICONST_1);
                            mv.visitInsn(Opcodes.IRETURN);
                            mv.visitLabel(runOriginal);
                        }
                    };
                }
                if (Rw115Mappings.METHOD_SETTINGS_LOAD_FROM_FS.equals(name)
                        && Rw115Mappings.DESC_SETTINGS_LOAD_FROM_FS.equals(desc)) {
                    loadSites[0]++;
                    return new MethodVisitor(ASM_API, mv) {
                        @Override
                        public void visitInsn(int opcode) {
                            if (opcode == Opcodes.RETURN) {
                                mv.visitVarInsn(Opcodes.ALOAD, 0);
                                mv.visitMethodInsn(
                                        Opcodes.INVOKESTATIC,
                                        HOOKS_OWNER,
                                        "onSettingsLoaded",
                                        "(Ljava/lang/Object;)V",
                                        false);
                            }
                            super.visitInsn(opcode);
                        }
                    };
                }
                return mv;
            }
        };

        cr.accept(cv, ClassReader.SKIP_FRAMES);
        hookHealth.recordHookCount("SettingsEngine.saveToFs", saveSites[0], 1);
        hookHealth.recordHookCount("SettingsEngine.loadFromFs", loadSites[0], 1);
        if (saveSites[0] != 1 || loadSites[0] != 1) {
            hookHealth.logLoudWarningIfUnhealthy();
        }
        TasLogger.info("Instrumented SettingsEngine read-only save guard & windowed override.");
        return cw.toByteArray();
    }

    // -------------------------------------------------------------------------
    // 6. Projectile (Canonicalize Render-Gated Cosmetic Particle Timers in Saves)
    // -------------------------------------------------------------------------
    private byte[] transformProjectile(ClassLoader loader, byte[] originalBytes) {
        ClassReader cr = new ClassReader(originalBytes);
        ClassWriter cw = new SafeClassWriter(cr, ClassWriter.COMPUTE_MAXS, loader);
        final int[] sites = new int[]{0};

        ClassVisitor cv = new ClassVisitor(ASM_API, cw) {
            @Override
            public MethodVisitor visitMethod(int access, String name, String desc, String sig, String[] ex) {
                MethodVisitor mv = super.visitMethod(access, name, desc, sig, ex);
                if (Rw115Mappings.METHOD_PROJECTILE_WRITE_STREAM.equals(name)
                        && Rw115Mappings.DESC_SAVER_WRITE_STREAM.equals(desc)) {
                    return new MethodVisitor(ASM_API, mv) {
                        @Override
                        public void visitFieldInsn(int opcode, String owner, String fName, String fDesc) {
                            super.visitFieldInsn(opcode, owner, fName, fDesc);
                            if (opcode == Opcodes.GETFIELD
                                    && Rw115Mappings.CLASS_PROJECTILE.equals(owner)
                                    && "F".equals(fDesc)
                                    && (Rw115Mappings.FIELD_PROJECTILE_SMOKE_TIMER.equals(fName)
                                            || Rw115Mappings.FIELD_PROJECTILE_SPARK_TIMER.equals(fName))) {
                                sites[0]++;
                                super.visitMethodInsn(
                                        Opcodes.INVOKESTATIC,
                                        HOOKS_OWNER,
                                        "canonicalizeCosmeticTimer",
                                        "(F)F",
                                        false);
                            }
                        }
                    };
                }
                return mv;
            }
        };

        cr.accept(cv, 0);
        hookHealth.recordHookCount("Projectile.cosmeticTimers", sites[0], 2);
        if (sites[0] != 2) {
            TasLogger.warn("Projectile cosmetic timer canonicalization matched " + sites[0] + " site(s) (expected 2)!");
            hookHealth.logLoudWarningIfUnhealthy();
        }
        TasLogger.info("Instrumented Projectile save canonicalization (sites=" + sites[0] + ").");
        return cw.toByteArray();
    }
}
