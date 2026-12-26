package rwtas.bridge;

import rwtas.core.TasLogger;
import rwtas.determinism.StateHasher;
import rwtas.movie.MovieHeader;
import rwtas.movie.TasCommand;
import rwtas.movie.TasWaypoint;
import rwtas.movie.UnitTracker;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * Package-internal bridge for singleplayer {@code CommandController} staging/capture/injection,
 * live unit/action enumeration, and movie header metadata.
 *
 * <p>Every match-scoped method requires a non-null {@link SingleplayerSessionGuard} issued by
 * {@link EngineBridge#verifySingleplayerSession(Object)} and fails closed immediately if missing.</p>
 */
final class CommandBridge {

    private CommandBridge() {
    }

    static int getStagedCommandCount(SingleplayerSessionGuard guard, Object engine) {
        if (guard == null || !guard.isForEngine(engine) || !CommandHandles.isReady() || !CoreHandles.isReady()) {
            return 0;
        }
        try {
            Object cmdCtrl = CoreHandles.cmdControllerField.get(engine);
            if (cmdCtrl == null) {
                return 0;
            }
            Object pending = CommandHandles.cmdPendingSpField.get(cmdCtrl);
            if (pending instanceof Collection) {
                return ((Collection<?>) pending).size();
            }
            return 0;
        } catch (Throwable t) {
            return 0;
        }
    }

    @SuppressWarnings("unchecked")
    static List<Object> getPendingCommandList(SingleplayerSessionGuard guard, Object engine) {
        if (guard == null || !guard.isForEngine(engine) || !CommandHandles.isReady() || !CoreHandles.isReady()) {
            return null;
        }
        try {
            Object cmdCtrl = CoreHandles.cmdControllerField.get(engine);
            if (cmdCtrl == null) {
                return null;
            }
            Object pending = CommandHandles.cmdPendingSpField.get(cmdCtrl);
            return (pending instanceof List) ? (List<Object>) pending : null;
        } catch (Throwable t) {
            return null;
        }
    }

    static boolean isPlayerCommand(SingleplayerSessionGuard guard, Object engine, Object rwCommand) {
        if (guard == null
                || !guard.isForEngine(engine)
                || rwCommand == null
                || !CommandHandles.isReady()
                || !CoreHandles.isReady()) {
            return false;
        }
        try {
            Object playerTeam = CoreHandles.playerTeamField.get(engine);
            Object cmdTeam = CommandHandles.cmdTeamField.get(rwCommand);
            Object cmdPlayer = CommandHandles.cmdPlayerField.get(rwCommand);
            return (playerTeam != null && (playerTeam.equals(cmdTeam) || playerTeam.equals(cmdPlayer)))
                    || (cmdTeam != null && !CommandHandles.teamIsAiField.getBoolean(cmdTeam));
        } catch (Throwable t) {
            return false;
        }
    }

    static byte[][] capturePendingAiCommandBytes(SingleplayerSessionGuard guard, Object engine) throws Throwable {
        if (guard == null
                || !guard.isForEngine(engine)
                || !CommandHandles.isReady()
                || !SidecarHandles.isReady()) {
            return new byte[0][];
        }
        List<Object> pending = getPendingCommandList(guard, engine);
        if (pending == null || pending.isEmpty()) {
            return new byte[0][];
        }
        List<byte[]> serialized = new ArrayList<byte[]>();
        for (int i = 0; i < pending.size(); i++) {
            Object cmd = pending.get(i);
            if (cmd == null || isPlayerCommand(guard, engine, cmd)) {
                continue;
            }
            Object outStream = SidecarHandles.outStreamCtor.newInstance();
            CommandHandles.cmdWriteStreamMethod.invoke(cmd, outStream);
            byte[] bytes = (byte[]) SidecarHandles.outStreamToBytesMethod.invoke(outStream);
            if (bytes != null && bytes.length > 0) {
                serialized.add(bytes);
            }
        }
        return serialized.toArray(new byte[serialized.size()][]);
    }

    static void restorePendingAiCommandBytes(
            SingleplayerSessionGuard guard, Object engine, byte[][] payloads) throws Throwable {
        if (guard == null
                || !guard.isForEngine(engine)
                || !CommandHandles.isReady()
                || !SidecarHandles.isReady()
                || !CoreHandles.isReady()) {
            return;
        }
        Object cmdCtrl = CoreHandles.cmdControllerField.get(engine);
        if (cmdCtrl == null) {
            return;
        }
        CommandHandles.cmdClearAllMethod.invoke(cmdCtrl);
        if (payloads == null || payloads.length == 0) {
            return;
        }
        List<Object> pending = getPendingCommandList(guard, engine);
        if (pending == null) {
            return;
        }
        for (byte[] data : payloads) {
            if (data == null || data.length == 0) {
                continue;
            }
            Object cmd = CommandHandles.cmdCreateEmptyMethod.invoke(cmdCtrl);
            Object inStream = SidecarHandles.inStreamBytesCtor.newInstance((Object) data);
            CommandHandles.cmdReadStreamMethod.invoke(cmd, inStream);
            CommandHandles.cmdIssuedIgtField.setInt(cmd, CoreHandles.igtMsField.getInt(engine));
            pending.add(cmd);
        }
    }

    static TasCommand captureEngineCommand(
            SingleplayerSessionGuard guard, Object rwCommand, int tick, int seq, UnitTracker tracker) {
        if (guard == null || rwCommand == null || !CommandHandles.isReady() || !CoreHandles.isReady()) {
            return null;
        }
        try {
            Object teamObj = CommandHandles.cmdTeamField.get(rwCommand);
            int teamId = teamObj != null ? CoreHandles.teamIdField.getInt(teamObj) : 0;

            Object playerObj = CommandHandles.cmdPlayerField.get(rwCommand);
            Integer commandingPlayerId = playerObj != null
                    ? Integer.valueOf(CoreHandles.teamIdField.getInt(playerObj))
                    : null;

            long[] unitIds = extractCommandUnitIds(rwCommand);
            String[] unitTags = tracker != null ? tracker.resolveTagsForIds(unitIds) : null;

            Object wpObj = CommandHandles.cmdWaypointField.get(rwCommand);
            TasWaypoint wp = wpObj != null ? captureWaypoint(wpObj) : null;

            String actionId = null;
            Object actionIdObj = CommandHandles.cmdActionIdField.get(rwCommand);
            if (actionIdObj != null) {
                Object rawStr = CommandHandles.actionIdValueMethod.invoke(actionIdObj);
                actionId = rawStr != null ? TasCommand.normalizeActionId(rawStr.toString()) : null;
            }

            Float actionX = null;
            Float actionY = null;
            Object actionPosObj = CommandHandles.cmdActionPosField.get(rwCommand);
            if (actionPosObj != null) {
                actionX = Float.valueOf(CommandHandles.pointFXField.getFloat(actionPosObj));
                actionY = Float.valueOf(CommandHandles.pointFYField.getFloat(actionPosObj));
            }

            long actionTargetUnitId = -1L;
            Object actionTargetObj = CommandHandles.cmdActionTargetUnitField.get(rwCommand);
            if (actionTargetObj != null) {
                actionTargetUnitId = CommandHandles.gameObjectIdField.getLong(actionTargetObj);
            }

            String attackMode = null;
            Object atkModeObj = CommandHandles.cmdAttackModeField.get(rwCommand);
            if (atkModeObj instanceof Enum) {
                attackMode = ((Enum<?>) atkModeObj).name();
            }

            Float rallyX = null;
            Float rallyY = null;
            Object rallyObj = CommandHandles.cmdRallyPointField.get(rwCommand);
            if (rallyObj != null) {
                rallyX = Float.valueOf(CommandHandles.pointFXField.getFloat(rallyObj));
                rallyY = Float.valueOf(CommandHandles.pointFYField.getFloat(rallyObj));
            }

            return new TasCommand(
                    tick,
                    seq,
                    teamId,
                    commandingPlayerId,
                    unitIds,
                    unitTags,
                    wp,
                    actionId,
                    actionX,
                    actionY,
                    actionTargetUnitId,
                    attackMode,
                    rallyX,
                    rallyY,
                    CommandHandles.cmdStopField.getBoolean(rwCommand),
                    CommandHandles.cmdAddToQueueField.getBoolean(rwCommand),
                    CommandHandles.cmdReplaceActiveField.getBoolean(rwCommand),
                    CommandHandles.cmdStopOrUndoField.getBoolean(rwCommand),
                    CommandHandles.cmdDedupWaypointField.getBoolean(rwCommand),
                    CommandHandles.cmdSharedMaskField.getShort(rwCommand),
                    CommandHandles.cmdIsSystemField.getBoolean(rwCommand),
                    CommandHandles.cmdSysStepRateField.getFloat(rwCommand),
                    CommandHandles.cmdSysFloatTField.getFloat(rwCommand),
                    CommandHandles.cmdSysActionField.getInt(rwCommand));
        } catch (Throwable t) {
            TasLogger.error("Failed to capture RW Command", t);
            return null;
        }
    }

    private static long[] extractCommandUnitIds(Object rwCommand) throws Throwable {
        List<Long> idList = new ArrayList<Long>();
        Object refsObj = CommandHandles.cmdUnitRefsField.get(rwCommand);
        if (refsObj instanceof List) {
            List<?> refs = (List<?>) refsObj;
            for (int i = 0; i < refs.size(); i++) {
                Object u = refs.get(i);
                if (u != null) {
                    idList.add(Long.valueOf(CommandHandles.gameObjectIdField.getLong(u)));
                }
            }
        }
        Object idsObj = CommandHandles.cmdUnitIdsField.get(rwCommand);
        if (idsObj instanceof List) {
            List<?> ids = (List<?>) idsObj;
            for (int i = 0; i < ids.size(); i++) {
                Object idVal = ids.get(i);
                if (idVal instanceof Number) {
                    idList.add(Long.valueOf(((Number) idVal).longValue()));
                }
            }
        }
        long[] unitIds = new long[idList.size()];
        for (int i = 0; i < idList.size(); i++) {
            unitIds[i] = idList.get(i).longValue();
        }
        return unitIds;
    }

    static TasWaypoint captureWaypoint(Object wpObj) throws Throwable {
        Object typeObj = CommandHandles.wpTypeField.get(wpObj);
        String typeName = (typeObj instanceof Enum) ? ((Enum<?>) typeObj).name() : "move";

        String buildType = null;
        Object buildTypeObj = CommandHandles.wpBuildTypeField.get(wpObj);
        if (buildTypeObj != null) {
            Object idStr = CommandHandles.unitTypeIdMethod.invoke(buildTypeObj);
            buildType = idStr != null ? idStr.toString() : null;
        }

        long targetUnitId = CommandHandles.wpTargetIdField.getLong(wpObj);
        if (targetUnitId == -1L) {
            Object targetUnitObj = CommandHandles.wpTargetUnitField.get(wpObj);
            if (targetUnitObj != null) {
                targetUnitId = CommandHandles.gameObjectIdField.getLong(targetUnitObj);
            }
        }

        String wpActionId = null;
        Object wpActionObj = CommandHandles.wpActionIdField.get(wpObj);
        if (wpActionObj != null) {
            Object raw = CommandHandles.actionIdValueMethod.invoke(wpActionObj);
            wpActionId = raw != null ? TasCommand.normalizeActionId(raw.toString()) : null;
        }

        return new TasWaypoint(
                typeName,
                buildType,
                CommandHandles.wpBuildQueueField.getInt(wpObj),
                CommandHandles.wpXField.getFloat(wpObj),
                CommandHandles.wpYField.getFloat(wpObj),
                targetUnitId,
                CommandHandles.wpForceField.getBoolean(wpObj),
                CommandHandles.wpExtraXField.getFloat(wpObj),
                CommandHandles.wpExtraYField.getFloat(wpObj),
                CommandHandles.wpFlagMField.getBoolean(wpObj),
                CommandHandles.wpAddedByActionField.getBoolean(wpObj),
                wpActionId);
    }

    @SuppressWarnings("unchecked")
    static Object buildEngineCommand(SingleplayerSessionGuard guard, Object engine, TasCommand cmd) {
        if (guard == null
                || !guard.isForEngine(engine)
                || cmd == null
                || !CommandHandles.isReady()
                || !CoreHandles.isReady()) {
            return null;
        }
        try {
            Object cmdCtrl = CoreHandles.cmdControllerField.get(engine);
            if (cmdCtrl == null) {
                return null;
            }
            Object rwCmd = CommandHandles.cmdCreateEmptyMethod.invoke(cmdCtrl);
            Object team = CoreHandles.teamGetByIdMethod.invoke(null, Integer.valueOf(cmd.teamId));
            if (team == null) {
                team = CoreHandles.playerTeamField.get(engine);
            }
            CommandHandles.cmdTeamField.set(rwCmd, team);
            CommandHandles.cmdIssuedIgtField.setInt(rwCmd, CoreHandles.igtMsField.getInt(engine));

            if (cmd.commandingPlayerId != null) {
                Object playerTeam = CoreHandles.teamGetByIdMethod.invoke(null, cmd.commandingPlayerId);
                CommandHandles.cmdPlayerField.set(rwCmd, playerTeam);
            }

            List<Object> unitIdList = (List<Object>) CommandHandles.cmdUnitIdsField.get(rwCmd);
            if (unitIdList != null && cmd.unitIds.length > 0) {
                for (long uid : cmd.unitIds) {
                    unitIdList.add(Long.valueOf(uid));
                }
            }

            if (cmd.waypoint != null) {
                CommandHandles.cmdWaypointField.set(rwCmd, buildEngineWaypoint(cmd.waypoint));
            }

            if (cmd.actionId != null) {
                Object aid = CommandHandles.actionIdOfMethod.invoke(null, cmd.actionId);
                CommandHandles.cmdActionIdField.set(rwCmd, aid);
            } else {
                CommandHandles.cmdActionIdField.set(rwCmd, CommandHandles.actionEmptyField.get(null));
            }

            if (cmd.actionX != null && cmd.actionY != null) {
                CommandHandles.cmdActionPosField.set(
                        rwCmd, CommandHandles.pointFCtor.newInstance(cmd.actionX, cmd.actionY));
            }

            if (cmd.actionTargetUnitId >= 0L) {
                Object targetUnit = CommandHandles.gameObjectFindUnitMethod.invoke(
                        null, Long.valueOf(cmd.actionTargetUnitId), Boolean.TRUE);
                CommandHandles.cmdActionTargetUnitField.set(rwCmd, targetUnit);
            }

            if (cmd.attackMode != null && CommandHandles.attackModeByName != null) {
                CommandHandles.cmdAttackModeField.set(rwCmd, CommandHandles.attackModeByName.get(cmd.attackMode));
            }

            if (cmd.rallyX != null && cmd.rallyY != null) {
                CommandHandles.cmdRallyPointField.set(
                        rwCmd, CommandHandles.pointFCtor.newInstance(cmd.rallyX, cmd.rallyY));
            }

            CommandHandles.cmdStopField.setBoolean(rwCmd, cmd.stop);
            CommandHandles.cmdAddToQueueField.setBoolean(rwCmd, cmd.addToQueue);
            CommandHandles.cmdReplaceActiveField.setBoolean(rwCmd, cmd.replaceActive);
            CommandHandles.cmdStopOrUndoField.setBoolean(rwCmd, cmd.stopOrUndo);
            CommandHandles.cmdDedupWaypointField.setBoolean(rwCmd, cmd.dedupWaypoint);

            if (cmd.sharedControlMask != 0) {
                CommandHandles.cmdSharedMaskField.setShort(rwCmd, cmd.sharedControlMask);
            } else {
                CommandHandles.cmdPrepareServerMethod.invoke(rwCmd);
            }

            CommandHandles.cmdIsSystemField.setBoolean(rwCmd, cmd.systemCommand);
            if (cmd.systemCommand) {
                CommandHandles.cmdSysStepRateField.setFloat(rwCmd, cmd.systemStepRate);
                CommandHandles.cmdSysFloatTField.setFloat(rwCmd, cmd.systemFloatT);
                CommandHandles.cmdSysActionField.setInt(rwCmd, cmd.systemAction);
            }
            return rwCmd;
        } catch (Throwable t) {
            TasLogger.error("Failed to construct RW Command from " + cmd, t);
            return null;
        }
    }

    private static Object buildEngineWaypoint(TasWaypoint wp) throws Throwable {
        Object rwWp = CommandHandles.waypointCtor.newInstance();
        Object wpType = CommandHandles.waypointTypeByName != null
                ? CommandHandles.waypointTypeByName.get(wp.type)
                : null;
        if (wpType == null && CommandHandles.waypointTypeByName != null) {
            wpType = CommandHandles.waypointTypeByName.get("move");
        }
        CommandHandles.wpTypeField.set(rwWp, wpType);
        if (wp.buildType != null) {
            Object unitType = CommandHandles.unitTypeByNameMethod.invoke(null, wp.buildType);
            if (unitType == null) {
                TasLogger.warn("Could not resolve build UnitType '" + wp.buildType + "' while building waypoint.");
            }
            CommandHandles.wpBuildTypeField.set(rwWp, unitType);
        }
        CommandHandles.wpBuildQueueField.setInt(rwWp, wp.buildQueueIndex);
        CommandHandles.wpXField.setFloat(rwWp, wp.x);
        CommandHandles.wpYField.setFloat(rwWp, wp.y);
        CommandHandles.wpTargetIdField.setLong(rwWp, wp.targetUnitId);
        CommandHandles.wpTargetUnitField.set(rwWp, null);
        CommandHandles.wpForceField.setBoolean(rwWp, wp.forceHighPriority);
        CommandHandles.wpExtraXField.setFloat(rwWp, wp.extraX);
        CommandHandles.wpExtraYField.setFloat(rwWp, wp.extraY);
        CommandHandles.wpFlagMField.setBoolean(rwWp, wp.flagM);
        CommandHandles.wpAddedByActionField.setBoolean(rwWp, wp.addedByAction);
        if (wp.waypointActionId != null) {
            CommandHandles.wpActionIdField.set(
                    rwWp, CommandHandles.actionIdOfMethod.invoke(null, wp.waypointActionId));
        }
        return rwWp;
    }

    static boolean enqueuePlayerCommand(SingleplayerSessionGuard guard, Object engine, TasCommand cmd) {
        if (guard == null || !guard.isForEngine(engine) || cmd == null || !CommandHandles.isReady()) {
            return false;
        }
        List<Object> pending = getPendingCommandList(guard, engine);
        if (pending == null) {
            return false;
        }
        Object rwCmd = buildEngineCommand(guard, engine, cmd);
        if (rwCmd == null) {
            return false;
        }
        pending.add(rwCmd);
        return true;
    }

    static int getLiveUnitCount(SingleplayerSessionGuard guard, Object engine) {
        if (guard == null
                || !guard.isForEngine(engine)
                || !CommandHandles.isReady()
                || !CoreHandles.isReady()
                || !CoreHandles.gameEngineClass.isInstance(engine)) {
            return 0;
        }
        try {
            Object liveObj = CommandHandles.unitLiveListField.get(null);
            return (liveObj instanceof List) ? ((List<?>) liveObj).size() : 0;
        } catch (Throwable t) {
            return 0;
        }
    }

    static List<UnitTracker.LiveUnitInfo> listLiveUnits(SingleplayerSessionGuard guard, Object engine) {
        List<UnitTracker.LiveUnitInfo> out = new ArrayList<UnitTracker.LiveUnitInfo>();
        if (guard == null
                || !guard.isForEngine(engine)
                || !CommandHandles.isReady()
                || !CoreHandles.isReady()
                || !CoreHandles.gameEngineClass.isInstance(engine)) {
            return out;
        }
        try {
            Object liveObj = CommandHandles.unitLiveListField.get(null);
            if (!(liveObj instanceof List)) {
                return out;
            }
            List<?> liveList = (List<?>) liveObj;
            int n = liveList.size();
            for (int i = 0; i < n; i++) {
                Object u = liveList.get(i);
                if (u == null || !CommandHandles.unitClass.isInstance(u)) {
                    continue;
                }
                if (CommandHandles.unitIsDeadField.getBoolean(u) || CommandHandles.treeClass.isInstance(u)) {
                    continue;
                }
                long id = CommandHandles.gameObjectIdField.getLong(u);
                float x = CommandHandles.gameObjectXField.getFloat(u);
                float y = CommandHandles.gameObjectYField.getFloat(u);
                Object team = CommandHandles.unitTeamField.get(u);
                int teamId = team != null ? CoreHandles.teamIdField.getInt(team) : -1;
                Object typeObj = CommandHandles.unitGetTypeMethod.invoke(u);
                String typeName = "unknown";
                if (typeObj != null) {
                    Object s = CommandHandles.unitTypeIdMethod.invoke(typeObj);
                    if (s != null) {
                        typeName = s.toString();
                    }
                }
                boolean orderable = CommandHandles.orderableUnitClass.isInstance(u);
                boolean building = Boolean.TRUE.equals(CommandHandles.unitIsBuildingMethod.invoke(u));
                boolean cannotOrder = Boolean.TRUE.equals(CommandHandles.unitCannotBeOrderedMethod.invoke(u));
                out.add(new UnitTracker.LiveUnitInfo(id, typeName, teamId, x, y, orderable, building, cannotOrder));
            }
        } catch (Throwable t) {
            TasLogger.error("Failed to list live units", t);
        }
        return out;
    }

    static List<String> listAvailableActionIds(SingleplayerSessionGuard guard, Object engine, long unitId) {
        List<String> ids = new ArrayList<String>();
        if (guard == null || !guard.isForEngine(engine) || !CommandHandles.isReady()) {
            return ids;
        }
        try {
            Object unit = CommandHandles.gameObjectFindUnitMethod.invoke(null, Long.valueOf(unitId), Boolean.TRUE);
            if (unit == null) {
                return ids;
            }
            Object actionsObj = CommandHandles.unitGetActionsMethod.invoke(unit);
            if (actionsObj instanceof List) {
                List<?> actions = (List<?>) actionsObj;
                for (int i = 0; i < actions.size(); i++) {
                    Object act = actions.get(i);
                    if (act == null) {
                        continue;
                    }
                    if (!Boolean.TRUE.equals(
                            CommandHandles.actionIsAvailableMethod.invoke(act, unit, Boolean.FALSE))) {
                        continue;
                    }
                    Object aid = CommandHandles.actionGetIdMethod.invoke(act);
                    if (aid != null) {
                        Object raw = CommandHandles.actionIdValueMethod.invoke(aid);
                        String norm = raw != null ? TasCommand.normalizeActionId(raw.toString()) : null;
                        if (norm != null) {
                            ids.add(norm);
                        }
                    }
                }
            }
        } catch (Throwable t) {
            TasLogger.error("Failed to list available actions for unit " + unitId, t);
        }
        return ids;
    }

    static String getRwVersionString(Object engine) {
        String detected = getDetectedRwVersionString(engine);
        return detected != null ? detected : "1.15";
    }

    static String getDetectedRwVersionString(Object engine) {
        if (engine == null || !CoreHandles.isReady()) {
            return null;
        }
        try {
            Object v = CoreHandles.engineVersionStrMethod.invoke(engine);
            return v != null ? v.toString() : null;
        } catch (Throwable t) {
            return null;
        }
    }

    static int getDetectedGameCode(Object engine) {
        if (engine == null || !CoreHandles.isReady()) {
            return -1;
        }
        try {
            Object v = CoreHandles.engineGameCodeMethod.invoke(engine, Boolean.TRUE);
            return v instanceof Number ? ((Number) v).intValue() : -1;
        } catch (Throwable t) {
            return -1;
        }
    }

    static String getGameModeName(Object engine) {
        if (engine == null || !CoreHandles.isReady()) {
            return "campaign";
        }
        try {
            Object mission = CoreHandles.missionEngineField.get(engine);
            return mission != null ? "campaign" : "skirmish";
        } catch (Throwable t) {
            return "campaign";
        }
    }

    static int getSettingsAiDifficulty(Object engine) {
        if (engine == null || !CoreHandles.isReady()) {
            return 0;
        }
        try {
            Object settings = CoreHandles.settingsField.get(engine);
            return settings != null ? CoreHandles.settingsAiDifficultyField.getInt(settings) : 0;
        } catch (Throwable t) {
            return 0;
        }
    }

    static List<MovieHeader.ModEntry> getEnabledMods(Object engine) {
        List<MovieHeader.ModEntry> result = new ArrayList<MovieHeader.ModEntry>();
        if (engine == null || !CoreHandles.isReady() || !CommandHandles.isReady()) {
            return result;
        }
        try {
            Object modEngine = CoreHandles.modEngineField.get(engine);
            if (modEngine == null) {
                return result;
            }
            Object enabledObj = CommandHandles.modGetEnabledMethod.invoke(modEngine);
            if (enabledObj instanceof List) {
                List<?> enabled = (List<?>) enabledObj;
                for (int i = 0; i < enabled.size(); i++) {
                    Object info = enabled.get(i);
                    if (info == null) {
                        continue;
                    }
                    Object nameObj = CommandHandles.modInfoGetNameMethod.invoke(info);
                    Object idObj = CommandHandles.modInfoIdField.get(info);
                    int hash = ((Integer) CommandHandles.modInfoGetHashMethod.invoke(info)).intValue();
                    result.add(new MovieHeader.ModEntry(
                            idObj != null ? idObj.toString() : "",
                            nameObj != null ? nameObj.toString() : "",
                            Integer.toHexString(hash)));
                }
            }
        } catch (Throwable t) {
            TasLogger.error("Failed to query enabled mods", t);
        }
        return result;
    }

    static String computeMapResourceSha256(Object engine) {
        if (engine == null || !CoreHandles.isReady()) {
            return "";
        }
        String mapPath = EngineBridge.getMapPath(engine);
        if (mapPath == null || mapPath.isEmpty()) {
            return "";
        }
        String normalized = mapPath.replace('\\', '/');
        String resource = normalized.startsWith("assets/") ? normalized : ("assets/" + normalized);
        ClassLoader cl = engine.getClass().getClassLoader();
        if (cl == null) {
            cl = ClassLoader.getSystemClassLoader();
        }
        try (InputStream in = cl.getResourceAsStream(resource)) {
            if (in == null) {
                return "";
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream(8192);
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) != -1) {
                out.write(buf, 0, n);
            }
            return StateHasher.sha256Hex(out.toByteArray());
        } catch (Throwable t) {
            return "";
        }
    }
}
