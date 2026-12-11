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
 * Package-internal bridge for {@code CommandController} staging/capture/injection,
 * live unit/action enumeration, and movie header metadata.
 */
final class CommandBridge {

    private CommandBridge() {
    }

    static int getStagedCommandCount(Object engine) {
        try {
            Object cmdCtrl = RwHandles.cmdControllerField.get(engine);
            if (cmdCtrl == null) {
                return 0;
            }
            Object pending = RwHandles.cmdPendingSpField.get(cmdCtrl);
            if (pending instanceof Collection) {
                return ((Collection<?>) pending).size();
            }
            return 0;
        } catch (Throwable t) {
            return 0;
        }
    }

    @SuppressWarnings("unchecked")
    static List<Object> getPendingCommandList(Object engine) {
        if (engine == null || !RwHandles.initialized) {
            return null;
        }
        try {
            Object cmdCtrl = RwHandles.cmdControllerField.get(engine);
            if (cmdCtrl == null) {
                return null;
            }
            Object pending = RwHandles.cmdPendingSpField.get(cmdCtrl);
            return (pending instanceof List) ? (List<Object>) pending : null;
        } catch (Throwable t) {
            return null;
        }
    }

    static boolean isPlayerCommand(Object engine, Object rwCommand) {
        if (engine == null || rwCommand == null || !RwHandles.initialized) {
            return false;
        }
        try {
            Object playerTeam = RwHandles.playerTeamField.get(engine);
            Object cmdTeam = RwHandles.cmdTeamField.get(rwCommand);
            Object cmdPlayer = RwHandles.cmdPlayerField.get(rwCommand);
            return (playerTeam != null && (playerTeam.equals(cmdTeam) || playerTeam.equals(cmdPlayer)))
                    || (cmdTeam != null && !RwHandles.teamIsAiField.getBoolean(cmdTeam));
        } catch (Throwable t) {
            return false;
        }
    }

    static byte[][] capturePendingAiCommandBytes(Object engine) throws Throwable {
        List<Object> pending = getPendingCommandList(engine);
        if (pending == null || pending.isEmpty()) {
            return new byte[0][];
        }
        List<byte[]> serialized = new ArrayList<byte[]>();
        for (int i = 0; i < pending.size(); i++) {
            Object cmd = pending.get(i);
            if (cmd == null || isPlayerCommand(engine, cmd)) {
                continue;
            }
            Object outStream = RwHandles.outStreamCtor.newInstance();
            RwHandles.cmdWriteStreamMethod.invoke(cmd, outStream);
            byte[] bytes = (byte[]) RwHandles.outStreamToBytesMethod.invoke(outStream);
            if (bytes != null && bytes.length > 0) {
                serialized.add(bytes);
            }
        }
        return serialized.toArray(new byte[serialized.size()][]);
    }

    static void restorePendingAiCommandBytes(Object engine, byte[][] payloads) throws Throwable {
        Object cmdCtrl = RwHandles.cmdControllerField.get(engine);
        if (cmdCtrl == null) {
            return;
        }
        RwHandles.cmdClearAllMethod.invoke(cmdCtrl);
        if (payloads == null || payloads.length == 0) {
            return;
        }
        List<Object> pending = getPendingCommandList(engine);
        if (pending == null) {
            return;
        }
        for (byte[] data : payloads) {
            if (data == null || data.length == 0) {
                continue;
            }
            Object cmd = RwHandles.cmdCreateEmptyMethod.invoke(cmdCtrl);
            Object inStream = RwHandles.inStreamBytesCtor.newInstance((Object) data);
            RwHandles.cmdReadStreamMethod.invoke(cmd, inStream);
            RwHandles.cmdIssuedIgtField.setInt(cmd, RwHandles.igtMsField.getInt(engine));
            pending.add(cmd);
        }
    }

    static TasCommand captureEngineCommand(Object rwCommand, int tick, int seq, UnitTracker tracker) {
        if (rwCommand == null || !RwHandles.initialized) {
            return null;
        }
        try {
            Object teamObj = RwHandles.cmdTeamField.get(rwCommand);
            int teamId = teamObj != null ? RwHandles.teamIdField.getInt(teamObj) : 0;

            Object playerObj = RwHandles.cmdPlayerField.get(rwCommand);
            Integer commandingPlayerId = playerObj != null
                    ? Integer.valueOf(RwHandles.teamIdField.getInt(playerObj))
                    : null;

            long[] unitIds = extractCommandUnitIds(rwCommand);
            String[] unitTags = tracker != null ? tracker.resolveTagsForIds(unitIds) : null;

            Object wpObj = RwHandles.cmdWaypointField.get(rwCommand);
            TasWaypoint wp = wpObj != null ? captureWaypoint(wpObj) : null;

            String actionId = null;
            Object actionIdObj = RwHandles.cmdActionIdField.get(rwCommand);
            if (actionIdObj != null) {
                Object rawStr = RwHandles.actionIdValueMethod.invoke(actionIdObj);
                actionId = rawStr != null ? TasCommand.normalizeActionId(rawStr.toString()) : null;
            }

            Float actionX = null;
            Float actionY = null;
            Object actionPosObj = RwHandles.cmdActionPosField.get(rwCommand);
            if (actionPosObj != null) {
                actionX = Float.valueOf(RwHandles.pointFXField.getFloat(actionPosObj));
                actionY = Float.valueOf(RwHandles.pointFYField.getFloat(actionPosObj));
            }

            long actionTargetUnitId = -1L;
            Object actionTargetObj = RwHandles.cmdActionTargetUnitField.get(rwCommand);
            if (actionTargetObj != null) {
                actionTargetUnitId = RwHandles.gameObjectIdField.getLong(actionTargetObj);
            }

            String attackMode = null;
            Object atkModeObj = RwHandles.cmdAttackModeField.get(rwCommand);
            if (atkModeObj instanceof Enum) {
                attackMode = ((Enum<?>) atkModeObj).name();
            }

            Float rallyX = null;
            Float rallyY = null;
            Object rallyObj = RwHandles.cmdRallyPointField.get(rwCommand);
            if (rallyObj != null) {
                rallyX = Float.valueOf(RwHandles.pointFXField.getFloat(rallyObj));
                rallyY = Float.valueOf(RwHandles.pointFYField.getFloat(rallyObj));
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
                    RwHandles.cmdStopField.getBoolean(rwCommand),
                    RwHandles.cmdAddToQueueField.getBoolean(rwCommand),
                    RwHandles.cmdReplaceActiveField.getBoolean(rwCommand),
                    RwHandles.cmdStopOrUndoField.getBoolean(rwCommand),
                    RwHandles.cmdDedupWaypointField.getBoolean(rwCommand),
                    RwHandles.cmdSharedMaskField.getShort(rwCommand),
                    RwHandles.cmdIsSystemField.getBoolean(rwCommand),
                    RwHandles.cmdSysStepRateField.getFloat(rwCommand),
                    RwHandles.cmdSysFloatTField.getFloat(rwCommand),
                    RwHandles.cmdSysActionField.getInt(rwCommand));
        } catch (Throwable t) {
            TasLogger.error("Failed to capture RW Command", t);
            return null;
        }
    }

    private static long[] extractCommandUnitIds(Object rwCommand) throws Throwable {
        List<Long> idList = new ArrayList<Long>();
        Object refsObj = RwHandles.cmdUnitRefsField.get(rwCommand);
        if (refsObj instanceof List) {
            List<?> refs = (List<?>) refsObj;
            for (int i = 0; i < refs.size(); i++) {
                Object u = refs.get(i);
                if (u != null) {
                    idList.add(Long.valueOf(RwHandles.gameObjectIdField.getLong(u)));
                }
            }
        }
        Object idsObj = RwHandles.cmdUnitIdsField.get(rwCommand);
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

    private static TasWaypoint captureWaypoint(Object wpObj) throws Throwable {
        Object typeObj = RwHandles.wpTypeField.get(wpObj);
        String typeName = (typeObj instanceof Enum) ? ((Enum<?>) typeObj).name() : "move";

        String buildType = null;
        Object buildTypeObj = RwHandles.wpBuildTypeField.get(wpObj);
        if (buildTypeObj != null) {
            Object idStr = RwHandles.unitTypeIdMethod.invoke(buildTypeObj);
            buildType = idStr != null ? idStr.toString() : null;
        }

        long targetUnitId = RwHandles.wpTargetIdField.getLong(wpObj);
        if (targetUnitId == -1L) {
            Object targetUnitObj = RwHandles.wpTargetUnitField.get(wpObj);
            if (targetUnitObj != null) {
                targetUnitId = RwHandles.gameObjectIdField.getLong(targetUnitObj);
            }
        }

        String wpActionId = null;
        Object wpActionObj = RwHandles.wpActionIdField.get(wpObj);
        if (wpActionObj != null) {
            Object raw = RwHandles.actionIdValueMethod.invoke(wpActionObj);
            wpActionId = raw != null ? TasCommand.normalizeActionId(raw.toString()) : null;
        }

        return new TasWaypoint(
                typeName,
                buildType,
                RwHandles.wpBuildQueueField.getInt(wpObj),
                RwHandles.wpXField.getFloat(wpObj),
                RwHandles.wpYField.getFloat(wpObj),
                targetUnitId,
                RwHandles.wpForceField.getBoolean(wpObj),
                RwHandles.wpExtraXField.getFloat(wpObj),
                RwHandles.wpExtraYField.getFloat(wpObj),
                RwHandles.wpFlagMField.getBoolean(wpObj),
                RwHandles.wpAddedByActionField.getBoolean(wpObj),
                wpActionId);
    }

    @SuppressWarnings("unchecked")
    static Object buildEngineCommand(Object engine, TasCommand cmd) {
        if (engine == null || cmd == null || !RwHandles.initialized) {
            return null;
        }
        try {
            Object cmdCtrl = RwHandles.cmdControllerField.get(engine);
            if (cmdCtrl == null) {
                return null;
            }
            Object rwCmd = RwHandles.cmdCreateEmptyMethod.invoke(cmdCtrl);
            Object team = RwHandles.teamGetByIdMethod.invoke(null, Integer.valueOf(cmd.teamId));
            if (team == null) {
                team = RwHandles.playerTeamField.get(engine);
            }
            RwHandles.cmdTeamField.set(rwCmd, team);
            RwHandles.cmdIssuedIgtField.setInt(rwCmd, RwHandles.igtMsField.getInt(engine));

            if (cmd.commandingPlayerId != null) {
                Object playerTeam = RwHandles.teamGetByIdMethod.invoke(null, cmd.commandingPlayerId);
                RwHandles.cmdPlayerField.set(rwCmd, playerTeam);
            }

            List<Object> unitIdList = (List<Object>) RwHandles.cmdUnitIdsField.get(rwCmd);
            if (unitIdList != null && cmd.unitIds.length > 0) {
                for (long uid : cmd.unitIds) {
                    unitIdList.add(Long.valueOf(uid));
                }
            }

            if (cmd.waypoint != null) {
                RwHandles.cmdWaypointField.set(rwCmd, buildEngineWaypoint(cmd.waypoint));
            }

            if (cmd.actionId != null) {
                Object aid = RwHandles.actionIdOfMethod.invoke(null, cmd.actionId);
                RwHandles.cmdActionIdField.set(rwCmd, aid);
            } else {
                RwHandles.cmdActionIdField.set(rwCmd, RwHandles.actionEmptyField.get(null));
            }

            if (cmd.actionX != null && cmd.actionY != null) {
                RwHandles.cmdActionPosField.set(rwCmd, RwHandles.pointFCtor.newInstance(cmd.actionX, cmd.actionY));
            }

            if (cmd.actionTargetUnitId >= 0L) {
                Object targetUnit = RwHandles.gameObjectFindUnitMethod.invoke(
                        null, Long.valueOf(cmd.actionTargetUnitId), Boolean.TRUE);
                RwHandles.cmdActionTargetUnitField.set(rwCmd, targetUnit);
            }

            if (cmd.attackMode != null && RwHandles.attackModeByName != null) {
                RwHandles.cmdAttackModeField.set(rwCmd, RwHandles.attackModeByName.get(cmd.attackMode));
            }

            if (cmd.rallyX != null && cmd.rallyY != null) {
                RwHandles.cmdRallyPointField.set(rwCmd, RwHandles.pointFCtor.newInstance(cmd.rallyX, cmd.rallyY));
            }

            RwHandles.cmdStopField.setBoolean(rwCmd, cmd.stop);
            RwHandles.cmdAddToQueueField.setBoolean(rwCmd, cmd.addToQueue);
            RwHandles.cmdReplaceActiveField.setBoolean(rwCmd, cmd.replaceActive);
            RwHandles.cmdStopOrUndoField.setBoolean(rwCmd, cmd.stopOrUndo);
            RwHandles.cmdDedupWaypointField.setBoolean(rwCmd, cmd.dedupWaypoint);

            if (cmd.sharedControlMask != 0) {
                RwHandles.cmdSharedMaskField.setShort(rwCmd, cmd.sharedControlMask);
            } else {
                RwHandles.cmdPrepareServerMethod.invoke(rwCmd);
            }

            RwHandles.cmdIsSystemField.setBoolean(rwCmd, cmd.systemCommand);
            if (cmd.systemCommand) {
                RwHandles.cmdSysStepRateField.setFloat(rwCmd, cmd.systemStepRate);
                RwHandles.cmdSysFloatTField.setFloat(rwCmd, cmd.systemFloatT);
                RwHandles.cmdSysActionField.setInt(rwCmd, cmd.systemAction);
            }
            return rwCmd;
        } catch (Throwable t) {
            TasLogger.error("Failed to construct RW Command from " + cmd, t);
            return null;
        }
    }

    private static Object buildEngineWaypoint(TasWaypoint wp) throws Throwable {
        Object rwWp = RwHandles.waypointCtor.newInstance();
        Object wpType = RwHandles.waypointTypeByName != null ? RwHandles.waypointTypeByName.get(wp.type) : null;
        if (wpType == null && RwHandles.waypointTypeByName != null) {
            wpType = RwHandles.waypointTypeByName.get("move");
        }
        RwHandles.wpTypeField.set(rwWp, wpType);
        if (wp.buildType != null) {
            Object unitType = RwHandles.unitTypeByNameMethod.invoke(null, wp.buildType);
            if (unitType == null) {
                TasLogger.warn("Could not resolve build UnitType '" + wp.buildType + "' while building waypoint.");
            }
            RwHandles.wpBuildTypeField.set(rwWp, unitType);
        }
        RwHandles.wpBuildQueueField.setInt(rwWp, wp.buildQueueIndex);
        RwHandles.wpXField.setFloat(rwWp, wp.x);
        RwHandles.wpYField.setFloat(rwWp, wp.y);
        RwHandles.wpTargetIdField.setLong(rwWp, wp.targetUnitId);
        RwHandles.wpTargetUnitField.set(rwWp, null);
        RwHandles.wpForceField.setBoolean(rwWp, wp.forceHighPriority);
        RwHandles.wpExtraXField.setFloat(rwWp, wp.extraX);
        RwHandles.wpExtraYField.setFloat(rwWp, wp.extraY);
        RwHandles.wpFlagMField.setBoolean(rwWp, wp.flagM);
        RwHandles.wpAddedByActionField.setBoolean(rwWp, wp.addedByAction);
        if (wp.waypointActionId != null) {
            RwHandles.wpActionIdField.set(rwWp, RwHandles.actionIdOfMethod.invoke(null, wp.waypointActionId));
        }
        return rwWp;
    }

    static boolean enqueuePlayerCommand(Object engine, TasCommand cmd) {
        if (!EngineBridge.isInTasEligibleMatch(engine)) {
            return false;
        }
        List<Object> pending = getPendingCommandList(engine);
        if (pending == null) {
            return false;
        }
        Object rwCmd = buildEngineCommand(engine, cmd);
        if (rwCmd == null) {
            return false;
        }
        pending.add(rwCmd);
        return true;
    }

    static List<UnitTracker.LiveUnitInfo> listLiveUnits(Object engine) {
        List<UnitTracker.LiveUnitInfo> out = new ArrayList<UnitTracker.LiveUnitInfo>();
        if (!RwHandles.initialized || engine == null || !RwHandles.gameEngineClass.isInstance(engine)) {
            return out;
        }
        try {
            Object liveObj = RwHandles.unitLiveListField.get(null);
            if (!(liveObj instanceof List)) {
                return out;
            }
            List<?> liveList = (List<?>) liveObj;
            int n = liveList.size();
            for (int i = 0; i < n; i++) {
                Object u = liveList.get(i);
                if (u == null || !RwHandles.unitClass.isInstance(u)) {
                    continue;
                }
                if (RwHandles.unitIsDeadField.getBoolean(u) || RwHandles.treeClass.isInstance(u)) {
                    continue;
                }
                long id = RwHandles.gameObjectIdField.getLong(u);
                float x = RwHandles.gameObjectXField.getFloat(u);
                float y = RwHandles.gameObjectYField.getFloat(u);
                Object team = RwHandles.unitTeamField.get(u);
                int teamId = team != null ? RwHandles.teamIdField.getInt(team) : -1;
                Object typeObj = RwHandles.unitGetTypeMethod.invoke(u);
                String typeName = "unknown";
                if (typeObj != null) {
                    Object s = RwHandles.unitTypeIdMethod.invoke(typeObj);
                    if (s != null) {
                        typeName = s.toString();
                    }
                }
                boolean orderable = RwHandles.orderableUnitClass.isInstance(u);
                boolean building = Boolean.TRUE.equals(RwHandles.unitIsBuildingMethod.invoke(u));
                boolean cannotOrder = Boolean.TRUE.equals(RwHandles.unitCannotBeOrderedMethod.invoke(u));
                out.add(new UnitTracker.LiveUnitInfo(id, typeName, teamId, x, y, orderable, building, cannotOrder));
            }
        } catch (Throwable t) {
            TasLogger.error("Failed to list live units", t);
        }
        return out;
    }

    static List<String> listAvailableActionIds(long unitId) {
        List<String> ids = new ArrayList<String>();
        if (!RwHandles.initialized) {
            return ids;
        }
        try {
            Object unit = RwHandles.gameObjectFindUnitMethod.invoke(null, Long.valueOf(unitId), Boolean.TRUE);
            if (unit == null) {
                return ids;
            }
            Object actionsObj = RwHandles.unitGetActionsMethod.invoke(unit);
            if (actionsObj instanceof List) {
                List<?> actions = (List<?>) actionsObj;
                for (int i = 0; i < actions.size(); i++) {
                    Object act = actions.get(i);
                    if (act == null) {
                        continue;
                    }
                    if (!Boolean.TRUE.equals(RwHandles.actionIsAvailableMethod.invoke(act, unit, Boolean.FALSE))) {
                        continue;
                    }
                    Object aid = RwHandles.actionGetIdMethod.invoke(act);
                    if (aid != null) {
                        Object raw = RwHandles.actionIdValueMethod.invoke(aid);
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
        if (engine == null || !RwHandles.initialized) {
            return null;
        }
        try {
            Object v = RwHandles.engineVersionStrMethod.invoke(engine);
            return v != null ? v.toString() : null;
        } catch (Throwable t) {
            return null;
        }
    }

    static int getDetectedGameCode(Object engine) {
        if (engine == null || !RwHandles.initialized) {
            return -1;
        }
        try {
            Object v = RwHandles.engineGameCodeMethod.invoke(engine, Boolean.TRUE);
            return v instanceof Number ? ((Number) v).intValue() : -1;
        } catch (Throwable t) {
            return -1;
        }
    }

    static String getGameModeName(Object engine) {
        if (engine == null || !RwHandles.initialized) {
            return "campaign";
        }
        try {
            Object mission = RwHandles.missionEngineField.get(engine);
            return mission != null ? "campaign" : "skirmish";
        } catch (Throwable t) {
            return "campaign";
        }
    }

    static int getSettingsAiDifficulty(Object engine) {
        if (engine == null || !RwHandles.initialized) {
            return 0;
        }
        try {
            Object settings = RwHandles.settingsField.get(engine);
            return settings != null ? RwHandles.settingsAiDifficultyField.getInt(settings) : 0;
        } catch (Throwable t) {
            return 0;
        }
    }

    static List<MovieHeader.ModEntry> getEnabledMods(Object engine) {
        List<MovieHeader.ModEntry> result = new ArrayList<MovieHeader.ModEntry>();
        if (engine == null || !RwHandles.initialized) {
            return result;
        }
        try {
            Object modEngine = RwHandles.modEngineField.get(engine);
            if (modEngine == null) {
                return result;
            }
            Object enabledObj = RwHandles.modGetEnabledMethod.invoke(modEngine);
            if (enabledObj instanceof List) {
                List<?> enabled = (List<?>) enabledObj;
                for (int i = 0; i < enabled.size(); i++) {
                    Object info = enabled.get(i);
                    if (info == null) {
                        continue;
                    }
                    Object nameObj = RwHandles.modInfoGetNameMethod.invoke(info);
                    Object idObj = RwHandles.modInfoIdField.get(info);
                    int hash = ((Integer) RwHandles.modInfoGetHashMethod.invoke(info)).intValue();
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
        if (engine == null || !RwHandles.initialized) {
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
