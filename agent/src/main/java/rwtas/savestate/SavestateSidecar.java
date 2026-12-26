package rwtas.savestate;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Immutable pure-data snapshot of all simulation-relevant engine state that Rusted Warfare's
 * native {@code GameSaver} omits, clobbers on load, or serializes lossily.
 *
 * <p>Holds ZERO live RW world object references so old game worlds can be garbage collected cleanly
 * and reloading a savestate can never mutate previously captured snapshots.</p>
 */
public final class SavestateSidecar {

    public final int tick;
    public final int igtMs;
    public final int globalSeed;
    public final long tasRngState;
    public final long tasRngCallCount;
    public final int corpseCounter;
    public final float stepAccum;
    public final float tickScale;
    public final float lastTickDelta;
    public final float stepRate;
    public final boolean victory;
    public final boolean defeat;
    public final boolean modalOpen;

    public final boolean hasMissionEngine;
    public final int missionTriggerTime;
    public final int missionVictoryTime;
    public final boolean missionBriefingPending;
    public final float missionCameraPanCooldown;

    public final TeamSnapshot[] teams;
    public final PathStateSnapshot pathState;
    public final UnitAiLinkSnapshot[] unitAiLinks;
    public final UnitRuntimeSnapshot[] unitRuntimes;
    public final TreeVisualSnapshot[] treeVisuals;
    public final byte[][] pendingAiCommands;
    public final long[] liveUnitOrder;
    public final GeoCellSnapshot[] geoCells;
    public final int geoMaxTeam;
    public final float mapFogRefreshTimer;
    public final ProjectileExtraSnapshot[] projectileExtras;

    public SavestateSidecar(
            int tick,
            int igtMs,
            int globalSeed,
            long tasRngState,
            long tasRngCallCount,
            int corpseCounter,
            float stepAccum,
            float tickScale,
            float lastTickDelta,
            float stepRate,
            boolean victory,
            boolean defeat,
            boolean modalOpen,
            boolean hasMissionEngine,
            int missionTriggerTime,
            int missionVictoryTime,
            boolean missionBriefingPending,
            float missionCameraPanCooldown,
            TeamSnapshot[] teams,
            PathStateSnapshot pathState,
            UnitAiLinkSnapshot[] unitAiLinks,
            UnitRuntimeSnapshot[] unitRuntimes,
            TreeVisualSnapshot[] treeVisuals) {
        this(tick, igtMs, globalSeed, tasRngState, tasRngCallCount, corpseCounter,
                stepAccum, tickScale, lastTickDelta, stepRate, victory, defeat, modalOpen,
                hasMissionEngine, missionTriggerTime, missionVictoryTime, missionBriefingPending,
                missionCameraPanCooldown, teams, pathState, unitAiLinks, unitRuntimes, treeVisuals,
                new byte[0][], new long[0], new GeoCellSnapshot[0], 0, 0.0f, new ProjectileExtraSnapshot[0]);
    }

    public SavestateSidecar(
            int tick,
            int igtMs,
            int globalSeed,
            long tasRngState,
            long tasRngCallCount,
            int corpseCounter,
            float stepAccum,
            float tickScale,
            float lastTickDelta,
            float stepRate,
            boolean victory,
            boolean defeat,
            boolean modalOpen,
            boolean hasMissionEngine,
            int missionTriggerTime,
            int missionVictoryTime,
            boolean missionBriefingPending,
            float missionCameraPanCooldown,
            TeamSnapshot[] teams,
            PathStateSnapshot pathState,
            UnitAiLinkSnapshot[] unitAiLinks,
            UnitRuntimeSnapshot[] unitRuntimes,
            TreeVisualSnapshot[] treeVisuals,
            byte[][] pendingAiCommands) {
        this(tick, igtMs, globalSeed, tasRngState, tasRngCallCount, corpseCounter,
                stepAccum, tickScale, lastTickDelta, stepRate, victory, defeat, modalOpen,
                hasMissionEngine, missionTriggerTime, missionVictoryTime, missionBriefingPending,
                missionCameraPanCooldown, teams, pathState, unitAiLinks, unitRuntimes, treeVisuals,
                pendingAiCommands, new long[0], new GeoCellSnapshot[0], 0, 0.0f, new ProjectileExtraSnapshot[0]);
    }

    public SavestateSidecar(
            int tick,
            int igtMs,
            int globalSeed,
            long tasRngState,
            long tasRngCallCount,
            int corpseCounter,
            float stepAccum,
            float tickScale,
            float lastTickDelta,
            float stepRate,
            boolean victory,
            boolean defeat,
            boolean modalOpen,
            boolean hasMissionEngine,
            int missionTriggerTime,
            int missionVictoryTime,
            boolean missionBriefingPending,
            float missionCameraPanCooldown,
            TeamSnapshot[] teams,
            PathStateSnapshot pathState,
            UnitAiLinkSnapshot[] unitAiLinks,
            UnitRuntimeSnapshot[] unitRuntimes,
            TreeVisualSnapshot[] treeVisuals,
            byte[][] pendingAiCommands,
            long[] liveUnitOrder,
            GeoCellSnapshot[] geoCells,
            int geoMaxTeam,
            float mapFogRefreshTimer,
            ProjectileExtraSnapshot[] projectileExtras) {
        this.tick = tick;
        this.igtMs = igtMs;
        this.globalSeed = globalSeed;
        this.tasRngState = tasRngState;
        this.tasRngCallCount = tasRngCallCount;
        this.corpseCounter = corpseCounter;
        this.stepAccum = stepAccum;
        this.tickScale = tickScale;
        this.lastTickDelta = lastTickDelta;
        this.stepRate = stepRate;
        this.victory = victory;
        this.defeat = defeat;
        this.modalOpen = modalOpen;
        this.hasMissionEngine = hasMissionEngine;
        this.missionTriggerTime = missionTriggerTime;
        this.missionVictoryTime = missionVictoryTime;
        this.missionBriefingPending = missionBriefingPending;
        this.missionCameraPanCooldown = missionCameraPanCooldown;
        this.teams = teams != null ? teams : new TeamSnapshot[0];
        this.pathState = pathState != null ? pathState : PathStateSnapshot.EMPTY;
        this.unitAiLinks = unitAiLinks != null ? unitAiLinks : new UnitAiLinkSnapshot[0];
        this.unitRuntimes = unitRuntimes != null ? unitRuntimes : new UnitRuntimeSnapshot[0];
        this.treeVisuals = treeVisuals != null ? treeVisuals : new TreeVisualSnapshot[0];
        this.pendingAiCommands = pendingAiCommands != null ? pendingAiCommands : new byte[0][];
        this.liveUnitOrder = liveUnitOrder != null ? liveUnitOrder : new long[0];
        this.geoCells = geoCells != null ? geoCells : new GeoCellSnapshot[0];
        this.geoMaxTeam = geoMaxTeam;
        this.mapFogRefreshTimer = mapFogRefreshTimer;
        this.projectileExtras = projectileExtras != null ? projectileExtras : new ProjectileExtraSnapshot[0];
    }

    /** Conservative heap footprint estimate in bytes for Greenzone RAM budgeting. */
    public int estimateBytes() {
        int bytes = 240;
        for (int i = 0; i < teams.length; i++) {
            bytes += teams[i].estimateBytes();
        }
        bytes += pathState.estimateBytes();
        bytes += unitAiLinks.length * 36;
        for (int i = 0; i < unitRuntimes.length; i++) {
            bytes += unitRuntimes[i].estimateBytes();
        }
        bytes += treeVisuals.length * 28;
        for (int i = 0; i < pendingAiCommands.length; i++) {
            bytes += 24 + (pendingAiCommands[i] != null ? pendingAiCommands[i].length : 0);
        }
        bytes += liveUnitOrder.length * 8;
        for (int i = 0; i < geoCells.length; i++) {
            bytes += geoCells[i].estimateBytes();
        }
        bytes += projectileExtras.length * 40;
        return bytes;
    }

    /**
     * Computes a deterministic 32-byte SHA-256 digest over every simulation-relevant field in this
     * sidecar (including teams, AI zones/groups, pathfinding state, unit runtimes, spatial-hash
     * cells, fog refresh timer, pending AI commands, and projectiles).
     */
    public byte[] computeSha256Digest() {
        return computeSha256Digest(this);
    }

    /** Computes a deterministic 32-byte SHA-256 digest for {@code sidecar}. */
    public static byte[] computeSha256Digest(SavestateSidecar sidecar) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            encodeSidecarDigest(sidecar, md);
            return md.digest();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private static void encodeSidecarDigest(SavestateSidecar s, MessageDigest md) {
        if (s == null || md == null) {
            return;
        }
        ByteArrayOutputStream baos = new ByteArrayOutputStream(1024);
        DataOutputStream out = new DataOutputStream(baos);
        try {
            out.writeInt(s.tick);
            out.writeInt(s.igtMs);
            out.writeInt(s.globalSeed);
            out.writeLong(s.tasRngState);
            out.writeLong(s.tasRngCallCount);
            out.writeInt(s.corpseCounter);
            out.writeInt(Float.floatToIntBits(s.stepAccum));
            out.writeInt(Float.floatToIntBits(s.tickScale));
            out.writeInt(Float.floatToIntBits(s.lastTickDelta));
            out.writeInt(Float.floatToIntBits(s.stepRate));
            out.writeBoolean(s.victory);
            out.writeBoolean(s.defeat);
            out.writeBoolean(s.modalOpen);
            out.writeBoolean(s.hasMissionEngine);
            if (s.hasMissionEngine) {
                out.writeInt(s.missionTriggerTime);
                out.writeInt(s.missionVictoryTime);
                out.writeBoolean(s.missionBriefingPending);
                out.writeInt(Float.floatToIntBits(s.missionCameraPanCooldown));
            }
            encodeTeamsToDigest(s.teams, out);
            encodePathStateToDigest(s.pathState, out);
            encodeUnitLinksAndRuntimesToDigest(s.unitAiLinks, s.unitRuntimes, out);
            encodeTreesCommandsAndGeoToDigest(
                    s.treeVisuals,
                    s.pendingAiCommands,
                    s.liveUnitOrder,
                    s.geoMaxTeam,
                    s.geoCells,
                    s.mapFogRefreshTimer,
                    s.projectileExtras,
                    out);
            out.flush();
        } catch (IOException e) {
            throw new IllegalStateException("Unexpected IOException on ByteArrayOutputStream", e);
        }
        md.update(baos.toByteArray());
    }

    private static void encodeTeamsToDigest(TeamSnapshot[] teams, DataOutputStream out) throws IOException {
        out.writeInt(teams.length);
        for (int i = 0; i < teams.length; i++) {
            TeamSnapshot t = teams[i];
            out.writeInt(t.teamId);
            out.writeLong(Double.doubleToLongBits(t.exactCredits));
            out.writeLong(Double.doubleToLongBits(t.creditsPrev));
            out.writeInt(t.creditsChange);
            out.writeLong(t.lastPingTime);
            out.writeInt(Float.floatToIntBits(t.resourceTimer));
            out.writeInt(t.defeatStartMs);
            out.writeBoolean(t.statsDirty);
            out.writeBoolean(t.hasEverHadUnits);
            out.writeBoolean(t.hasEverHadCommandCenter);
            out.writeInt(t.peakUnitCount);
            out.writeInt(t.cachedUnitCap);
            out.writeInt(t.cachedUnitCount);
            out.writeBoolean(t.aiState != null);
            if (t.aiState != null) {
                encodeAiTeamToDigest(out, t.aiState);
            }
        }
    }

    private static void encodeAiTeamToDigest(DataOutputStream out, AiTeamSnapshot ai) throws IOException {
        out.writeInt(Float.floatToIntBits(ai.baseAccum));
        out.writeInt(Float.floatToIntBits(ai.baseElapsed));
        out.writeInt(Float.floatToIntBits(ai.stratCooldown));
        out.writeInt(Float.floatToIntBits(ai.stratElapsed));
        out.writeBoolean(ai.defeated);
        out.writeInt(ai.defenseCount);
        out.writeInt(ai.waterCount);
        out.writeBoolean(ai.firstRunDelayed);
        out.writeBoolean(ai.firstRunPools);
        out.writeLong(ai.damagingBorderUnitId);
        out.writeInt(ai.cachedDifficulty);
        out.writeInt(Float.floatToIntBits(ai.startDelay));

        out.writeInt(ai.baseZones.length);
        for (int i = 0; i < ai.baseZones.length; i++) {
            AiBaseZoneSnapshot bz = ai.baseZones[i];
            out.writeInt(bz.zoneId);
            out.writeBoolean(bz.removed);
            out.writeInt(Float.floatToIntBits(bz.accumDelta));
            out.writeBoolean(bz.underAttack);
            out.writeBoolean(bz.underAttackRaw);
            out.writeInt(Float.floatToIntBits(bz.attackTimer));
            out.writeInt(bz.statY);
            out.writeInt(bz.buildAttempts);
            out.writeInt(bz.buildFailures);
            out.writeInt(bz.emptyPlanCount);
            out.writeInt(bz.statG);
            out.writeBoolean(bz.needBuilder);
            out.writeInt(bz.buildingCount);
            out.writeInt(bz.builderCount);
            out.writeInt(bz.idleBuilderCount);
            out.writeInt(bz.reclaimUnitCount);
            out.writeBoolean(bz.hasReclaimables);
        }

        out.writeInt(ai.attackGroups.length);
        for (int i = 0; i < ai.attackGroups.length; i++) {
            AiAttackGroupSnapshot ag = ai.attackGroups[i];
            out.writeInt(ag.zoneId);
            out.writeBoolean(ag.removed);
            out.writeInt(ag.baseZoneId);
            out.writeInt(Float.floatToIntBits(ag.waitTimer));
            out.writeInt(Float.floatToIntBits(ag.timerM));
            out.writeInt(Float.floatToIntBits(ag.patrolTimer));
            out.writeInt(Float.floatToIntBits(ag.defendTimer));
            out.writeBoolean(ag.staging);
            out.writeBoolean(ag.stageReady);
            out.writeInt(Float.floatToIntBits(ag.stagePollTimer));
            out.writeInt(Float.floatToIntBits(ag.stageElapsed));
            out.writeBoolean(ag.attacking);
            out.writeLong(ag.targetUnitId);
            out.writeInt(Float.floatToIntBits(ag.age));
            out.writeInt(Float.floatToIntBits(ag.recruitCooldown));
            out.writeInt(Float.floatToIntBits(ag.orderCooldown));
            out.writeInt(ag.lastDamageMs);
            out.writeLong(ag.lastAttackerUnitId);
            out.writeInt(ag.moveTypeOrdinal);
        }

        out.writeInt(ai.transportGroups.length);
        for (int i = 0; i < ai.transportGroups.length; i++) {
            AiTransportGroupSnapshot tg = ai.transportGroups[i];
            out.writeInt(tg.zoneId);
            out.writeBoolean(tg.removed);
            out.writeInt(tg.baseZoneId);
            out.writeInt(Float.floatToIntBits(tg.timerE));
            out.writeInt(Float.floatToIntBits(tg.timerF));
            out.writeInt(Float.floatToIntBits(tg.timerG));
            out.writeInt(Float.floatToIntBits(tg.timerH));
            out.writeInt(Float.floatToIntBits(tg.timerI));
            out.writeInt(Float.floatToIntBits(tg.timerJ));
            out.writeInt(Float.floatToIntBits(tg.timerK));
            out.writeInt(tg.desiredCount);
        }
    }

    private static void encodePathStateToDigest(PathStateSnapshot pathState, DataOutputStream out) throws IOException {
        out.writeInt(pathState.nextRequestId);
        out.writeInt(pathState.costLayers.length);
        for (int i = 0; i < pathState.costLayers.length; i++) {
            CostLayerSnapshot cl = pathState.costLayers[i];
            out.writeInt(cl.movementTypeOrdinal);
            out.writeInt(cl.lastRebuildTick);
            out.writeInt(cl.skipCount);
            out.writeBoolean(cl.skipPending);
            out.writeBoolean(cl.dirty);
            out.writeInt(cl.rebuildCount);
        }
        out.writeInt(pathState.requests.length);
        for (int i = 0; i < pathState.requests.length; i++) {
            PathRequestSnapshot r = pathState.requests[i];
            out.writeInt(r.id);
            out.writeInt(r.createdTick);
            out.writeShort(r.startX);
            out.writeShort(r.startY);
            out.writeBoolean(r.startDir != null);
            if (r.startDir != null) {
                out.writeInt(Float.floatToIntBits(r.startDir.floatValue()));
            }
            out.writeBoolean(r.startFlag);
            out.writeShort(r.endX);
            out.writeShort(r.endY);
            out.writeShort(r.endRadius);
            out.writeInt(r.movementTypeOrdinal);
            out.writeBoolean(r.pFlag);
            out.writeInt(r.qInt);
            out.writeBoolean(r.lowPriority);
            out.writeInt(Float.floatToIntBits(r.initialDelay));
            out.writeInt(Float.floatToIntBits(r.remainingDelay));
            out.writeBoolean(r.ready);
            out.writeBoolean(r.started);
            out.writeBoolean(r.cancelled);
            if (r.solvedPathCoords == null) {
                out.writeInt(-1);
            } else {
                out.writeInt(r.solvedPathCoords.length);
                for (int j = 0; j < r.solvedPathCoords.length; j++) {
                    out.writeShort(r.solvedPathCoords[j]);
                }
            }
        }
        out.writeInt(pathState.inFlightIndices.length);
        for (int i = 0; i < pathState.inFlightIndices.length; i++) {
            out.writeInt(pathState.inFlightIndices[i]);
        }
        out.writeInt(pathState.unitBindings.length);
        for (int i = 0; i < pathState.unitBindings.length; i++) {
            out.writeLong(pathState.unitBindings[i].unitId);
            out.writeInt(pathState.unitBindings[i].requestIndex);
        }
    }

    private static void encodeUnitLinksAndRuntimesToDigest(
            UnitAiLinkSnapshot[] unitAiLinks,
            UnitRuntimeSnapshot[] unitRuntimes,
            DataOutputStream out) throws IOException {
        out.writeInt(unitAiLinks.length);
        for (int i = 0; i < unitAiLinks.length; i++) {
            UnitAiLinkSnapshot lk = unitAiLinks[i];
            out.writeLong(lk.unitId);
            out.writeBoolean(lk.aiRegistered);
            out.writeInt(lk.baseTeamId);
            out.writeInt(lk.baseZoneId);
            out.writeBoolean(lk.baseReachable);
        }
        out.writeInt(unitRuntimes.length);
        for (int i = 0; i < unitRuntimes.length; i++) {
            UnitRuntimeSnapshot u = unitRuntimes[i];
            out.writeLong(u.unitId);
            out.writeBoolean(u.separationDirty);
            out.writeInt(u.turrets.length);
            for (int t = 0; t < u.turrets.length; t++) {
                TurretExtraSnapshot ts = u.turrets[t];
                out.writeInt(Float.floatToIntBits(ts.idleAngle));
                out.writeBoolean(ts.flagG);
                out.writeInt(Float.floatToIntBits(ts.sweepTimer));
                out.writeInt(Float.floatToIntBits(ts.sweepTarget));
                out.writeBoolean(ts.flagM);
            }
            out.writeBoolean(u.isOrderable);
            out.writeInt(Float.floatToIntBits(u.targetScanTimer));
            out.writeInt(Float.floatToIntBits(u.stuckTimer));
            out.writeBoolean(u.firstTickInit);
            out.writeBoolean(u.neighborActive);
            out.writeInt(u.neighborNextMs);
            out.writeInt(u.neighborUnitIds.length);
            for (int j = 0; j < u.neighborUnitIds.length; j++) {
                out.writeLong(u.neighborUnitIds[j]);
            }
            out.writeInt(u.neighborDists.length);
            for (int j = 0; j < u.neighborDists.length; j++) {
                out.writeInt(Float.floatToIntBits(u.neighborDists[j]));
            }
            out.writeInt(Float.floatToIntBits(u.hoverBobPhase));
            out.writeLong(u.collisionUnitId);
            out.writeInt(u.collisionTick);
            out.writeInt(u.formationGroupId);
            out.writeBoolean(u.repairActive);
            out.writeBoolean(u.blockedMove);
        }
    }

    private static void encodeTreesCommandsAndGeoToDigest(
            TreeVisualSnapshot[] treeVisuals,
            byte[][] pendingAiCommands,
            long[] liveUnitOrder,
            int geoMaxTeam,
            GeoCellSnapshot[] geoCells,
            float mapFogRefreshTimer,
            ProjectileExtraSnapshot[] projectileExtras,
            DataOutputStream out) throws IOException {
        out.writeInt(treeVisuals.length);
        for (int i = 0; i < treeVisuals.length; i++) {
            out.writeLong(treeVisuals[i].unitId);
            out.writeInt(Float.floatToIntBits(treeVisuals[i].scale));
            out.writeInt(treeVisuals[i].frameY);
        }
        out.writeInt(pendingAiCommands.length);
        for (int i = 0; i < pendingAiCommands.length; i++) {
            byte[] cmdBytes = pendingAiCommands[i];
            if (cmdBytes == null) {
                out.writeInt(-1);
            } else {
                out.writeInt(cmdBytes.length);
                out.write(cmdBytes);
            }
        }
        out.writeInt(liveUnitOrder.length);
        for (int i = 0; i < liveUnitOrder.length; i++) {
            out.writeLong(liveUnitOrder[i]);
        }
        out.writeInt(geoMaxTeam);
        out.writeInt(geoCells.length);
        for (int i = 0; i < geoCells.length; i++) {
            GeoCellSnapshot gc = geoCells[i];
            out.writeShort(gc.cellIndex);
            out.writeInt(Float.floatToIntBits(gc.maxRadius));
            out.writeInt(gc.unitIds.length);
            for (int j = 0; j < gc.unitIds.length; j++) {
                out.writeLong(gc.unitIds[j]);
            }
        }
        out.writeInt(Float.floatToIntBits(mapFogRefreshTimer));
        out.writeInt(projectileExtras.length);
        for (int i = 0; i < projectileExtras.length; i++) {
            ProjectileExtraSnapshot p = projectileExtras[i];
            out.writeLong(p.projId);
            out.writeInt(Float.floatToIntBits(p.velX));
            out.writeInt(Float.floatToIntBits(p.velY));
            out.writeInt(Float.floatToIntBits(p.velZ));
            out.writeInt(Float.floatToIntBits(p.wobblePhase));
        }
    }

    /**
     * Compares every deterministic field bit-for-bit against {@code other}.
     *
     * @return {@code null} if identical, or a concise diff description listing mismatches
     */
    public String diffAgainst(SavestateSidecar other) {
        if (other == null) {
            return "other sidecar is null";
        }
        StringBuilder sb = new StringBuilder();
        checkInt(sb, "tick", this.tick, other.tick);
        checkInt(sb, "igtMs", this.igtMs, other.igtMs);
        checkInt(sb, "globalSeed", this.globalSeed, other.globalSeed);
        checkLong(sb, "tasRngState", this.tasRngState, other.tasRngState);
        checkLong(sb, "tasRngCallCount", this.tasRngCallCount, other.tasRngCallCount);
        checkInt(sb, "corpseCounter", this.corpseCounter, other.corpseCounter);
        checkFloat(sb, "stepAccum", this.stepAccum, other.stepAccum);
        checkFloat(sb, "tickScale", this.tickScale, other.tickScale);
        checkFloat(sb, "lastTickDelta", this.lastTickDelta, other.lastTickDelta);
        checkFloat(sb, "stepRate", this.stepRate, other.stepRate);
        checkBool(sb, "victory", this.victory, other.victory);
        checkBool(sb, "defeat", this.defeat, other.defeat);
        checkBool(sb, "modalOpen", this.modalOpen, other.modalOpen);
        checkBool(sb, "hasMissionEngine", this.hasMissionEngine, other.hasMissionEngine);
        if (this.hasMissionEngine && other.hasMissionEngine) {
            checkInt(sb, "missionTriggerTime", this.missionTriggerTime, other.missionTriggerTime);
            checkInt(sb, "missionVictoryTime", this.missionVictoryTime, other.missionVictoryTime);
            checkBool(sb, "missionBriefingPending", this.missionBriefingPending, other.missionBriefingPending);
            checkFloat(sb, "missionCameraPanCooldown", this.missionCameraPanCooldown, other.missionCameraPanCooldown);
        }
        if (this.teams.length != other.teams.length) {
            appendDiff(sb, "teams.length", String.valueOf(this.teams.length), String.valueOf(other.teams.length));
        } else {
            for (int i = 0; i < this.teams.length; i++) {
                TeamSnapshot a = this.teams[i];
                TeamSnapshot b = other.teams[i];
                if (!a.equals(b)) {
                    appendDiff(sb, "team[" + i + "]", a.toString(), b.toString());
                }
            }
        }
        this.pathState.appendDiff(sb, other.pathState);
        if (this.unitAiLinks.length != other.unitAiLinks.length) {
            appendDiff(sb, "unitAiLinks.length", String.valueOf(this.unitAiLinks.length), String.valueOf(other.unitAiLinks.length));
        } else {
            for (int i = 0; i < this.unitAiLinks.length; i++) {
                if (!this.unitAiLinks[i].equals(other.unitAiLinks[i])) {
                    appendDiff(sb, "unitAiLinks[" + i + "]",
                            "unit=" + this.unitAiLinks[i].unitId + ",reg=" + this.unitAiLinks[i].aiRegistered + ",base=" + this.unitAiLinks[i].baseZoneId,
                            "unit=" + other.unitAiLinks[i].unitId + ",reg=" + other.unitAiLinks[i].aiRegistered + ",base=" + other.unitAiLinks[i].baseZoneId);
                    break;
                }
            }
        }
        if (this.unitRuntimes.length != other.unitRuntimes.length) {
            appendDiff(sb, "unitRuntimes.length", String.valueOf(this.unitRuntimes.length), String.valueOf(other.unitRuntimes.length));
        } else {
            for (int i = 0; i < this.unitRuntimes.length; i++) {
                if (!this.unitRuntimes[i].equals(other.unitRuntimes[i])) {
                    appendDiff(sb, "unitRuntimes[" + i + "]", this.unitRuntimes[i].toString(), other.unitRuntimes[i].toString());
                    break;
                }
            }
        }
        if (this.treeVisuals.length != other.treeVisuals.length) {
            appendDiff(sb, "treeVisuals.length", String.valueOf(this.treeVisuals.length), String.valueOf(other.treeVisuals.length));
        } else {
            for (int i = 0; i < this.treeVisuals.length; i++) {
                if (!this.treeVisuals[i].equals(other.treeVisuals[i])) {
                    appendDiff(sb, "treeVisuals[" + i + "]",
                            "unit=" + this.treeVisuals[i].unitId + ",scale=" + this.treeVisuals[i].scale + ",frameY=" + this.treeVisuals[i].frameY,
                            "unit=" + other.treeVisuals[i].unitId + ",scale=" + other.treeVisuals[i].scale + ",frameY=" + other.treeVisuals[i].frameY);
                    break;
                }
            }
        }
        if (this.pendingAiCommands.length != other.pendingAiCommands.length) {
            appendDiff(sb, "pendingAiCommands.length",
                    String.valueOf(this.pendingAiCommands.length),
                    String.valueOf(other.pendingAiCommands.length));
        } else {
            for (int i = 0; i < this.pendingAiCommands.length; i++) {
                if (!Arrays.equals(this.pendingAiCommands[i], other.pendingAiCommands[i])) {
                    appendDiff(sb, "pendingAiCommands[" + i + "]",
                            "len=" + (this.pendingAiCommands[i] != null ? this.pendingAiCommands[i].length : -1),
                            "len=" + (other.pendingAiCommands[i] != null ? other.pendingAiCommands[i].length : -1));
                    break;
                }
            }
        }
        if (this.liveUnitOrder.length != other.liveUnitOrder.length) {
            appendDiff(sb, "liveUnitOrder.length",
                    String.valueOf(this.liveUnitOrder.length),
                    String.valueOf(other.liveUnitOrder.length));
        } else {
            for (int i = 0; i < this.liveUnitOrder.length; i++) {
                if (this.liveUnitOrder[i] != other.liveUnitOrder[i]) {
                    appendDiff(sb, "liveUnitOrder[" + i + "]",
                            String.valueOf(this.liveUnitOrder[i]),
                            String.valueOf(other.liveUnitOrder[i]));
                    break;
                }
            }
        }
        checkInt(sb, "geoMaxTeam", this.geoMaxTeam, other.geoMaxTeam);
        if (this.geoCells.length != other.geoCells.length) {
            appendDiff(sb, "geoCells.length",
                    String.valueOf(this.geoCells.length),
                    String.valueOf(other.geoCells.length));
        } else {
            for (int i = 0; i < this.geoCells.length; i++) {
                if (!this.geoCells[i].equals(other.geoCells[i])) {
                    appendDiff(sb, "geoCells[" + i + "]",
                            this.geoCells[i].toString(),
                            other.geoCells[i].toString());
                    break;
                }
            }
        }
        checkFloat(sb, "mapFogRefreshTimer", this.mapFogRefreshTimer, other.mapFogRefreshTimer);
        if (this.projectileExtras.length != other.projectileExtras.length) {
            appendDiff(sb, "projectileExtras.length",
                    String.valueOf(this.projectileExtras.length),
                    String.valueOf(other.projectileExtras.length));
        } else {
            for (int i = 0; i < this.projectileExtras.length; i++) {
                if (!this.projectileExtras[i].equals(other.projectileExtras[i])) {
                    appendDiff(sb, "projectileExtras[" + i + "]",
                            this.projectileExtras[i].toString(),
                            other.projectileExtras[i].toString());
                    break;
                }
            }
        }
        return sb.length() == 0 ? null : sb.toString();
    }

    public String toSummaryString() {
        return "tick=" + tick
                + " igtMs=" + igtMs
                + " seed=" + globalSeed
                + " corpse=" + corpseCounter
                + " rngState=" + Long.toHexString(tasRngState)
                + " rngCalls=" + tasRngCallCount
                + " mission(trigger=" + missionTriggerTime + ",victory=" + missionVictoryTime + ",camCooldown=" + missionCameraPanCooldown + ")"
                + " teams=" + teams.length
                + " pathReqs=" + pathState.requests.length
                + " inFlight=" + pathState.inFlightIndices.length
                + " unitPaths=" + pathState.unitBindings.length
                + " aiLinks=" + unitAiLinks.length
                + " unitRt=" + unitRuntimes.length
                + " trees=" + treeVisuals.length
                + " pendingAiCmds=" + pendingAiCommands.length
                + " liveOrder=" + liveUnitOrder.length;
    }

    /**
     * Converts deterministic sidecar state into a pure JSON-serializable map for IPC desync
     * bisection diagnostics without exposing any live RW world references.
     */
    public Map<String, Object> toTelemetryMap() {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("tick", Integer.valueOf(tick));
        out.put("igtMs", Integer.valueOf(igtMs));
        out.put("globalSeed", Integer.valueOf(globalSeed));
        out.put("tasRngState", Long.toHexString(tasRngState));
        out.put("tasRngCallCount", Long.valueOf(tasRngCallCount));
        out.put("corpseCounter", Integer.valueOf(corpseCounter));
        out.put("stepAccum", Float.valueOf(stepAccum));
        out.put("tickScale", Float.valueOf(tickScale));
        out.put("lastTickDelta", Float.valueOf(lastTickDelta));
        out.put("stepRate", Float.valueOf(stepRate));
        out.put("victory", Boolean.valueOf(victory));
        out.put("defeat", Boolean.valueOf(defeat));
        out.put("modalOpen", Boolean.valueOf(modalOpen));
        out.put("hasMissionEngine", Boolean.valueOf(hasMissionEngine));
        out.put("missionTriggerTime", Integer.valueOf(missionTriggerTime));
        out.put("missionVictoryTime", Integer.valueOf(missionVictoryTime));
        out.put("missionBriefingPending", Boolean.valueOf(missionBriefingPending));
        out.put("missionCameraPanCooldown", Float.valueOf(missionCameraPanCooldown));
        out.put("geoMaxTeam", Integer.valueOf(geoMaxTeam));
        out.put("geoCellCount", Integer.valueOf(geoCells.length));
        out.put("mapFogRefreshTimer", Float.valueOf(mapFogRefreshTimer));
        out.put("pathRequestCount", Integer.valueOf(pathState.requests.length));
        out.put("pathInFlightCount", Integer.valueOf(pathState.inFlightIndices.length));
        out.put("pathUnitBindingCount", Integer.valueOf(pathState.unitBindings.length));
        out.put("unitAiLinkCount", Integer.valueOf(unitAiLinks.length));
        out.put("unitRuntimeCount", Integer.valueOf(unitRuntimes.length));
        out.put("treeVisualCount", Integer.valueOf(treeVisuals.length));
        out.put("pendingAiCommandCount", Integer.valueOf(pendingAiCommands.length));
        out.put("liveUnitOrderCount", Integer.valueOf(liveUnitOrder.length));
        out.put("liveUnitOrderHash", Integer.valueOf(Arrays.hashCode(liveUnitOrder)));
        out.put("projectileExtraCount", Integer.valueOf(projectileExtras.length));

        List<Object> teamList = new ArrayList<Object>(teams.length);
        for (int i = 0; i < teams.length; i++) {
            TeamSnapshot t = teams[i];
            Map<String, Object> tm = new LinkedHashMap<String, Object>();
            tm.put("teamId", Integer.valueOf(t.teamId));
            tm.put("exactCredits", Double.valueOf(t.exactCredits));
            tm.put("creditsPrev", Double.valueOf(t.creditsPrev));
            tm.put("creditsChange", Integer.valueOf(t.creditsChange));
            tm.put("resourceTimer", Float.valueOf(t.resourceTimer));
            tm.put("peakUnitCount", Integer.valueOf(t.peakUnitCount));
            tm.put("cachedUnitCap", Integer.valueOf(t.cachedUnitCap));
            tm.put("cachedUnitCount", Integer.valueOf(t.cachedUnitCount));
            tm.put("summary", t.toString());
            teamList.add(tm);
        }
        out.put("teams", teamList);
        out.put("summary", toSummaryString());
        return out;
    }

    static void checkInt(StringBuilder sb, String name, int a, int b) {
        if (a != b) {
            appendDiff(sb, name, String.valueOf(a), String.valueOf(b));
        }
    }

    static void checkLong(StringBuilder sb, String name, long a, long b) {
        if (a != b) {
            appendDiff(sb, name, String.valueOf(a), String.valueOf(b));
        }
    }

    static void checkBool(StringBuilder sb, String name, boolean a, boolean b) {
        if (a != b) {
            appendDiff(sb, name, String.valueOf(a), String.valueOf(b));
        }
    }

    static void checkFloat(StringBuilder sb, String name, float a, float b) {
        if (Float.floatToIntBits(a) != Float.floatToIntBits(b)) {
            appendDiff(sb, name, String.valueOf(a), String.valueOf(b));
        }
    }

    static void appendDiff(StringBuilder sb, String field, String a, String b) {
        if (sb.length() > 0) {
            sb.append("; ");
        }
        sb.append(field).append(": ").append(a).append(" != ").append(b);
    }

    static boolean floatEq(float a, float b) {
        return Float.floatToIntBits(a) == Float.floatToIntBits(b);
    }

    /** Exact team fields truncated, overwritten, or omitted by RW's Team serialization. */
    public static final class TeamSnapshot {
        public final int teamId;
        public final double exactCredits;
        public final double creditsPrev;
        public final int creditsChange;
        public final long lastPingTime;
        public final float resourceTimer;
        public final int defeatStartMs;
        public final boolean statsDirty;
        public final boolean hasEverHadUnits;
        public final boolean hasEverHadCommandCenter;
        public final int peakUnitCount;
        public final int cachedUnitCap;
        public final int cachedUnitCount;
        public final AiTeamSnapshot aiState;

        public TeamSnapshot(
                int teamId,
                double exactCredits,
                double creditsPrev,
                int creditsChange,
                long lastPingTime,
                float resourceTimer,
                int defeatStartMs,
                boolean statsDirty,
                boolean hasEverHadUnits,
                boolean hasEverHadCommandCenter,
                int peakUnitCount,
                AiTeamSnapshot aiState) {
            this(teamId, exactCredits, creditsPrev, creditsChange, lastPingTime, resourceTimer,
                    defeatStartMs, statsDirty, hasEverHadUnits, hasEverHadCommandCenter,
                    peakUnitCount, -1, -1, aiState);
        }

        public TeamSnapshot(
                int teamId,
                double exactCredits,
                double creditsPrev,
                int creditsChange,
                long lastPingTime,
                float resourceTimer,
                int defeatStartMs,
                boolean statsDirty,
                boolean hasEverHadUnits,
                boolean hasEverHadCommandCenter,
                int peakUnitCount,
                int cachedUnitCap,
                int cachedUnitCount,
                AiTeamSnapshot aiState) {
            this.teamId = teamId;
            this.exactCredits = exactCredits;
            this.creditsPrev = creditsPrev;
            this.creditsChange = creditsChange;
            this.lastPingTime = lastPingTime;
            this.resourceTimer = resourceTimer;
            this.defeatStartMs = defeatStartMs;
            this.statsDirty = statsDirty;
            this.hasEverHadUnits = hasEverHadUnits;
            this.hasEverHadCommandCenter = hasEverHadCommandCenter;
            this.peakUnitCount = peakUnitCount;
            this.cachedUnitCap = cachedUnitCap;
            this.cachedUnitCount = cachedUnitCount;
            this.aiState = aiState;
        }

        public int estimateBytes() {
            return 80 + (aiState != null ? aiState.estimateBytes() : 0);
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) {
                return true;
            }
            if (!(obj instanceof TeamSnapshot)) {
                return false;
            }
            TeamSnapshot o = (TeamSnapshot) obj;
            boolean aiEq = (aiState == null && o.aiState == null)
                    || (aiState != null && aiState.equals(o.aiState));
            return teamId == o.teamId
                    && Double.doubleToLongBits(exactCredits) == Double.doubleToLongBits(o.exactCredits)
                    && Double.doubleToLongBits(creditsPrev) == Double.doubleToLongBits(o.creditsPrev)
                    && creditsChange == o.creditsChange
                    && lastPingTime == o.lastPingTime
                    && floatEq(resourceTimer, o.resourceTimer)
                    && defeatStartMs == o.defeatStartMs
                    && statsDirty == o.statsDirty
                    && hasEverHadUnits == o.hasEverHadUnits
                    && hasEverHadCommandCenter == o.hasEverHadCommandCenter
                    && peakUnitCount == o.peakUnitCount
                    && cachedUnitCap == o.cachedUnitCap
                    && cachedUnitCount == o.cachedUnitCount
                    && aiEq;
        }

        @Override
        public int hashCode() {
            int h = teamId;
            long cBits = Double.doubleToLongBits(exactCredits);
            h = 31 * h + (int) (cBits ^ (cBits >>> 32));
            long pBits = Double.doubleToLongBits(creditsPrev);
            h = 31 * h + (int) (pBits ^ (pBits >>> 32));
            h = 31 * h + creditsChange;
            h = 31 * h + (int) (lastPingTime ^ (lastPingTime >>> 32));
            h = 31 * h + Float.floatToIntBits(resourceTimer);
            h = 31 * h + defeatStartMs;
            h = 31 * h + (statsDirty ? 1 : 0);
            h = 31 * h + (hasEverHadUnits ? 1 : 0);
            h = 31 * h + (hasEverHadCommandCenter ? 1 : 0);
            h = 31 * h + peakUnitCount;
            h = 31 * h + cachedUnitCap;
            h = 31 * h + cachedUnitCount;
            h = 31 * h + (aiState != null ? aiState.hashCode() : 0);
            return h;
        }

        @Override
        public String toString() {
            return "Team{id=" + teamId + ",credits=" + exactCredits + ",creditsPrev=" + creditsPrev
                    + ",creditsDelta=" + creditsChange + ",lastPing=" + lastPingTime
                    + ",resTimer=" + resourceTimer + ",defeatMs=" + defeatStartMs
                    + ",dirty=" + statsDirty + ",hadUnits=" + hasEverHadUnits
                    + ",hadCc=" + hasEverHadCommandCenter + ",peak=" + peakUnitCount
                    + ",cap=" + cachedUnitCap + ",cnt=" + cachedUnitCount
                    + (aiState != null ? ("," + aiState.toString()) : "") + "}";
        }
    }

    /** Omitted AIController runtime timers, flags, and zone subclass internal state. */
    public static final class AiTeamSnapshot {
        public final float baseAccum;
        public final float baseElapsed;
        public final float stratCooldown;
        public final float stratElapsed;
        public final boolean defeated;
        public final int defenseCount;
        public final int waterCount;
        public final boolean firstRunDelayed;
        public final boolean firstRunPools;
        public final long damagingBorderUnitId;
        public final int cachedDifficulty;
        public final float startDelay;
        public final AiBaseZoneSnapshot[] baseZones;
        public final AiAttackGroupSnapshot[] attackGroups;
        public final AiTransportGroupSnapshot[] transportGroups;

        public AiTeamSnapshot(
                float baseAccum,
                float baseElapsed,
                float stratCooldown,
                float stratElapsed,
                boolean defeated,
                int defenseCount,
                int waterCount,
                boolean firstRunDelayed,
                boolean firstRunPools,
                long damagingBorderUnitId,
                int cachedDifficulty,
                float startDelay,
                AiBaseZoneSnapshot[] baseZones,
                AiAttackGroupSnapshot[] attackGroups,
                AiTransportGroupSnapshot[] transportGroups) {
            this.baseAccum = baseAccum;
            this.baseElapsed = baseElapsed;
            this.stratCooldown = stratCooldown;
            this.stratElapsed = stratElapsed;
            this.defeated = defeated;
            this.defenseCount = defenseCount;
            this.waterCount = waterCount;
            this.firstRunDelayed = firstRunDelayed;
            this.firstRunPools = firstRunPools;
            this.damagingBorderUnitId = damagingBorderUnitId;
            this.cachedDifficulty = cachedDifficulty;
            this.startDelay = startDelay;
            this.baseZones = baseZones != null ? baseZones : new AiBaseZoneSnapshot[0];
            this.attackGroups = attackGroups != null ? attackGroups : new AiAttackGroupSnapshot[0];
            this.transportGroups = transportGroups != null ? transportGroups : new AiTransportGroupSnapshot[0];
        }

        public int estimateBytes() {
            return 96 + baseZones.length * 80 + attackGroups.length * 96 + transportGroups.length * 64;
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) {
                return true;
            }
            if (!(obj instanceof AiTeamSnapshot)) {
                return false;
            }
            AiTeamSnapshot o = (AiTeamSnapshot) obj;
            return floatEq(baseAccum, o.baseAccum)
                    && floatEq(baseElapsed, o.baseElapsed)
                    && floatEq(stratCooldown, o.stratCooldown)
                    && floatEq(stratElapsed, o.stratElapsed)
                    && defeated == o.defeated
                    && defenseCount == o.defenseCount
                    && waterCount == o.waterCount
                    && firstRunDelayed == o.firstRunDelayed
                    && firstRunPools == o.firstRunPools
                    && damagingBorderUnitId == o.damagingBorderUnitId
                    && cachedDifficulty == o.cachedDifficulty
                    && floatEq(startDelay, o.startDelay)
                    && Arrays.equals(baseZones, o.baseZones)
                    && Arrays.equals(attackGroups, o.attackGroups)
                    && Arrays.equals(transportGroups, o.transportGroups);
        }

        @Override
        public int hashCode() {
            int h = Float.floatToIntBits(baseAccum);
            h = 31 * h + Float.floatToIntBits(baseElapsed);
            h = 31 * h + Float.floatToIntBits(stratCooldown);
            h = 31 * h + Float.floatToIntBits(stratElapsed);
            h = 31 * h + (defeated ? 1 : 0);
            h = 31 * h + defenseCount;
            h = 31 * h + waterCount;
            h = 31 * h + Arrays.hashCode(baseZones);
            h = 31 * h + Arrays.hashCode(attackGroups);
            h = 31 * h + Arrays.hashCode(transportGroups);
            return h;
        }

        @Override
        public String toString() {
            return "AI{defeated=" + defeated + ",baseAccum=" + baseAccum + ",baseElapsed=" + baseElapsed
                    + ",stratCd=" + stratCooldown + ",stratElapsed=" + stratElapsed
                    + ",def=" + defenseCount + ",water=" + waterCount
                    + ",bases=" + baseZones.length + ",atks=" + attackGroups.length
                    + ",trans=" + transportGroups.length + "}";
        }
    }

    /** Omitted BaseZone runtime accumulator, flags, and counters matched by zone ID. */
    public static final class AiBaseZoneSnapshot {
        public final int zoneId;
        public final boolean removed;
        public final float accumDelta;
        public final boolean underAttack;
        public final boolean underAttackRaw;
        public final float attackTimer;
        public final int statY;
        public final int buildAttempts;
        public final int buildFailures;
        public final int emptyPlanCount;
        public final int statG;
        public final boolean needBuilder;
        public final int buildingCount;
        public final int builderCount;
        public final int idleBuilderCount;
        public final int reclaimUnitCount;
        public final boolean hasReclaimables;

        public AiBaseZoneSnapshot(
                int zoneId,
                boolean removed,
                float accumDelta,
                boolean underAttack,
                boolean underAttackRaw,
                float attackTimer,
                int statY,
                int buildAttempts,
                int buildFailures,
                int emptyPlanCount,
                int statG,
                boolean needBuilder,
                int buildingCount,
                int builderCount,
                int idleBuilderCount,
                int reclaimUnitCount,
                boolean hasReclaimables) {
            this.zoneId = zoneId;
            this.removed = removed;
            this.accumDelta = accumDelta;
            this.underAttack = underAttack;
            this.underAttackRaw = underAttackRaw;
            this.attackTimer = attackTimer;
            this.statY = statY;
            this.buildAttempts = buildAttempts;
            this.buildFailures = buildFailures;
            this.emptyPlanCount = emptyPlanCount;
            this.statG = statG;
            this.needBuilder = needBuilder;
            this.buildingCount = buildingCount;
            this.builderCount = builderCount;
            this.idleBuilderCount = idleBuilderCount;
            this.reclaimUnitCount = reclaimUnitCount;
            this.hasReclaimables = hasReclaimables;
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) {
                return true;
            }
            if (!(obj instanceof AiBaseZoneSnapshot)) {
                return false;
            }
            AiBaseZoneSnapshot o = (AiBaseZoneSnapshot) obj;
            return zoneId == o.zoneId
                    && removed == o.removed
                    && floatEq(accumDelta, o.accumDelta)
                    && underAttack == o.underAttack
                    && underAttackRaw == o.underAttackRaw
                    && floatEq(attackTimer, o.attackTimer)
                    && statY == o.statY
                    && buildAttempts == o.buildAttempts
                    && buildFailures == o.buildFailures
                    && emptyPlanCount == o.emptyPlanCount
                    && statG == o.statG
                    && needBuilder == o.needBuilder
                    && buildingCount == o.buildingCount
                    && builderCount == o.builderCount
                    && idleBuilderCount == o.idleBuilderCount
                    && reclaimUnitCount == o.reclaimUnitCount
                    && hasReclaimables == o.hasReclaimables;
        }

        @Override
        public int hashCode() {
            int h = zoneId;
            h = 31 * h + Float.floatToIntBits(accumDelta);
            h = 31 * h + (underAttack ? 1 : 0);
            h = 31 * h + buildingCount;
            h = 31 * h + builderCount;
            return h;
        }
    }

    /** Omitted AttackGroup runtime timers, staging state, and target/base references. */
    public static final class AiAttackGroupSnapshot {
        public final int zoneId;
        public final boolean removed;
        public final int baseZoneId;
        public final float waitTimer;
        public final float timerM;
        public final float patrolTimer;
        public final float defendTimer;
        public final boolean staging;
        public final boolean stageReady;
        public final float stagePollTimer;
        public final float stageElapsed;
        public final boolean attacking;
        public final long targetUnitId;
        public final float age;
        public final float recruitCooldown;
        public final float orderCooldown;
        public final int lastDamageMs;
        public final long lastAttackerUnitId;
        public final int moveTypeOrdinal;

        public AiAttackGroupSnapshot(
                int zoneId,
                boolean removed,
                int baseZoneId,
                float waitTimer,
                float timerM,
                float patrolTimer,
                float defendTimer,
                boolean staging,
                boolean stageReady,
                float stagePollTimer,
                float stageElapsed,
                boolean attacking,
                long targetUnitId,
                float age,
                float recruitCooldown,
                float orderCooldown,
                int lastDamageMs,
                long lastAttackerUnitId,
                int moveTypeOrdinal) {
            this.zoneId = zoneId;
            this.removed = removed;
            this.baseZoneId = baseZoneId;
            this.waitTimer = waitTimer;
            this.timerM = timerM;
            this.patrolTimer = patrolTimer;
            this.defendTimer = defendTimer;
            this.staging = staging;
            this.stageReady = stageReady;
            this.stagePollTimer = stagePollTimer;
            this.stageElapsed = stageElapsed;
            this.attacking = attacking;
            this.targetUnitId = targetUnitId;
            this.age = age;
            this.recruitCooldown = recruitCooldown;
            this.orderCooldown = orderCooldown;
            this.lastDamageMs = lastDamageMs;
            this.lastAttackerUnitId = lastAttackerUnitId;
            this.moveTypeOrdinal = moveTypeOrdinal;
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) {
                return true;
            }
            if (!(obj instanceof AiAttackGroupSnapshot)) {
                return false;
            }
            AiAttackGroupSnapshot o = (AiAttackGroupSnapshot) obj;
            return zoneId == o.zoneId
                    && removed == o.removed
                    && baseZoneId == o.baseZoneId
                    && floatEq(waitTimer, o.waitTimer)
                    && floatEq(timerM, o.timerM)
                    && floatEq(patrolTimer, o.patrolTimer)
                    && floatEq(defendTimer, o.defendTimer)
                    && staging == o.staging
                    && stageReady == o.stageReady
                    && floatEq(stagePollTimer, o.stagePollTimer)
                    && floatEq(stageElapsed, o.stageElapsed)
                    && attacking == o.attacking
                    && targetUnitId == o.targetUnitId
                    && floatEq(age, o.age)
                    && floatEq(recruitCooldown, o.recruitCooldown)
                    && floatEq(orderCooldown, o.orderCooldown)
                    && lastDamageMs == o.lastDamageMs
                    && lastAttackerUnitId == o.lastAttackerUnitId
                    && moveTypeOrdinal == o.moveTypeOrdinal;
        }

        @Override
        public int hashCode() {
            int h = zoneId;
            h = 31 * h + baseZoneId;
            h = 31 * h + Float.floatToIntBits(recruitCooldown);
            h = 31 * h + Float.floatToIntBits(orderCooldown);
            h = 31 * h + (attacking ? 1 : 0);
            return h;
        }
    }

    /** Omitted TransportGroup runtime timers and desired transport capacity. */
    public static final class AiTransportGroupSnapshot {
        public final int zoneId;
        public final boolean removed;
        public final int baseZoneId;
        public final float timerE;
        public final float timerF;
        public final float timerG;
        public final float timerH;
        public final float timerI;
        public final float timerJ;
        public final float timerK;
        public final int desiredCount;

        public AiTransportGroupSnapshot(
                int zoneId,
                boolean removed,
                int baseZoneId,
                float timerE,
                float timerF,
                float timerG,
                float timerH,
                float timerI,
                float timerJ,
                float timerK,
                int desiredCount) {
            this.zoneId = zoneId;
            this.removed = removed;
            this.baseZoneId = baseZoneId;
            this.timerE = timerE;
            this.timerF = timerF;
            this.timerG = timerG;
            this.timerH = timerH;
            this.timerI = timerI;
            this.timerJ = timerJ;
            this.timerK = timerK;
            this.desiredCount = desiredCount;
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) {
                return true;
            }
            if (!(obj instanceof AiTransportGroupSnapshot)) {
                return false;
            }
            AiTransportGroupSnapshot o = (AiTransportGroupSnapshot) obj;
            return zoneId == o.zoneId
                    && removed == o.removed
                    && baseZoneId == o.baseZoneId
                    && floatEq(timerE, o.timerE)
                    && floatEq(timerF, o.timerF)
                    && floatEq(timerG, o.timerG)
                    && floatEq(timerH, o.timerH)
                    && floatEq(timerI, o.timerI)
                    && floatEq(timerJ, o.timerJ)
                    && floatEq(timerK, o.timerK)
                    && desiredCount == o.desiredCount;
        }

        @Override
        public int hashCode() {
            int h = zoneId;
            h = 31 * h + baseZoneId;
            h = 31 * h + desiredCount;
            h = 31 * h + Float.floatToIntBits(timerH);
            return h;
        }
    }

    /** Per-unit omitted AI registration and cached home-base zone link. */
    public static final class UnitAiLinkSnapshot {
        public final long unitId;
        public final boolean aiRegistered;
        public final int baseTeamId;
        public final int baseZoneId;
        public final boolean baseReachable;

        public UnitAiLinkSnapshot(
                long unitId,
                boolean aiRegistered,
                int baseTeamId,
                int baseZoneId,
                boolean baseReachable) {
            this.unitId = unitId;
            this.aiRegistered = aiRegistered;
            this.baseTeamId = baseTeamId;
            this.baseZoneId = baseZoneId;
            this.baseReachable = baseReachable;
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) {
                return true;
            }
            if (!(obj instanceof UnitAiLinkSnapshot)) {
                return false;
            }
            UnitAiLinkSnapshot o = (UnitAiLinkSnapshot) obj;
            return unitId == o.unitId
                    && aiRegistered == o.aiRegistered
                    && baseTeamId == o.baseTeamId
                    && baseZoneId == o.baseZoneId
                    && baseReachable == o.baseReachable;
        }

        @Override
        public int hashCode() {
            int h = (int) (unitId ^ (unitId >>> 32));
            h = 31 * h + (aiRegistered ? 1 : 0);
            h = 31 * h + baseTeamId;
            h = 31 * h + baseZoneId;
            h = 31 * h + (baseReachable ? 1 : 0);
            return h;
        }
    }

    /** Omitted per-turret runtime fields (idle angle, idle-sweep timer/target, flags). */
    public static final class TurretExtraSnapshot {
        public final float idleAngle;
        public final boolean flagG;
        public final float sweepTimer;
        public final float sweepTarget;
        public final boolean flagM;

        public TurretExtraSnapshot(
                float idleAngle,
                boolean flagG,
                float sweepTimer,
                float sweepTarget,
                boolean flagM) {
            this.idleAngle = idleAngle;
            this.flagG = flagG;
            this.sweepTimer = sweepTimer;
            this.sweepTarget = sweepTarget;
            this.flagM = flagM;
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) {
                return true;
            }
            if (!(obj instanceof TurretExtraSnapshot)) {
                return false;
            }
            TurretExtraSnapshot o = (TurretExtraSnapshot) obj;
            return floatEq(idleAngle, o.idleAngle)
                    && flagG == o.flagG
                    && floatEq(sweepTimer, o.sweepTimer)
                    && floatEq(sweepTarget, o.sweepTarget)
                    && flagM == o.flagM;
        }

        @Override
        public int hashCode() {
            int h = Float.floatToIntBits(idleAngle);
            h = 31 * h + (flagG ? 1 : 0);
            h = 31 * h + Float.floatToIntBits(sweepTimer);
            h = 31 * h + Float.floatToIntBits(sweepTarget);
            h = 31 * h + (flagM ? 1 : 0);
            return h;
        }

        @Override
        public String toString() {
            return "Turret{idle=" + idleAngle + ",sweepT=" + sweepTimer + ",sweepDst=" + sweepTarget + "}";
        }
    }

    /** Omitted per-unit turret idle-sweep, targeting cooldown, and separation-cache state. */
    public static final class UnitRuntimeSnapshot {
        public final long unitId;
        public final boolean separationDirty;
        public final TurretExtraSnapshot[] turrets;
        public final boolean isOrderable;
        public final float targetScanTimer;
        public final float stuckTimer;
        public final boolean firstTickInit;
        public final boolean neighborActive;
        public final int neighborNextMs;
        public final long[] neighborUnitIds;
        public final float[] neighborDists;
        public final float hoverBobPhase;
        public final long collisionUnitId;
        public final int collisionTick;
        public final int formationGroupId;
        public final boolean repairActive;
        public final boolean blockedMove;

        public UnitRuntimeSnapshot(
                long unitId,
                boolean separationDirty,
                TurretExtraSnapshot[] turrets,
                boolean isOrderable,
                float targetScanTimer,
                float stuckTimer,
                boolean firstTickInit,
                boolean neighborActive,
                int neighborNextMs,
                long[] neighborUnitIds,
                float[] neighborDists) {
            this(unitId, separationDirty, turrets, isOrderable, targetScanTimer, stuckTimer,
                    firstTickInit, neighborActive, neighborNextMs, neighborUnitIds, neighborDists,
                    Float.NaN, -1L, 0, 0, false, false);
        }

        public UnitRuntimeSnapshot(
                long unitId,
                boolean separationDirty,
                TurretExtraSnapshot[] turrets,
                boolean isOrderable,
                float targetScanTimer,
                float stuckTimer,
                boolean firstTickInit,
                boolean neighborActive,
                int neighborNextMs,
                long[] neighborUnitIds,
                float[] neighborDists,
                float hoverBobPhase,
                long collisionUnitId,
                int collisionTick,
                int formationGroupId,
                boolean repairActive,
                boolean blockedMove) {
            this.unitId = unitId;
            this.separationDirty = separationDirty;
            this.turrets = turrets != null ? turrets : new TurretExtraSnapshot[0];
            this.isOrderable = isOrderable;
            this.targetScanTimer = targetScanTimer;
            this.stuckTimer = stuckTimer;
            this.firstTickInit = firstTickInit;
            this.neighborActive = neighborActive;
            this.neighborNextMs = neighborNextMs;
            this.neighborUnitIds = neighborUnitIds != null ? neighborUnitIds : new long[0];
            this.neighborDists = neighborDists != null ? neighborDists : new float[0];
            this.hoverBobPhase = hoverBobPhase;
            this.collisionUnitId = collisionUnitId;
            this.collisionTick = collisionTick;
            this.formationGroupId = formationGroupId;
            this.repairActive = repairActive;
            this.blockedMove = blockedMove;
        }

        public int estimateBytes() {
            return 84 + turrets.length * 32 + neighborUnitIds.length * 12;
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) {
                return true;
            }
            if (!(obj instanceof UnitRuntimeSnapshot)) {
                return false;
            }
            UnitRuntimeSnapshot o = (UnitRuntimeSnapshot) obj;
            if (unitId != o.unitId
                    || separationDirty != o.separationDirty
                    || isOrderable != o.isOrderable
                    || !floatEq(targetScanTimer, o.targetScanTimer)
                    || !floatEq(stuckTimer, o.stuckTimer)
                    || firstTickInit != o.firstTickInit
                    || neighborActive != o.neighborActive
                    || neighborNextMs != o.neighborNextMs
                    || !floatEq(hoverBobPhase, o.hoverBobPhase)
                    || collisionUnitId != o.collisionUnitId
                    || collisionTick != o.collisionTick
                    || formationGroupId != o.formationGroupId
                    || repairActive != o.repairActive
                    || blockedMove != o.blockedMove
                    || !Arrays.equals(turrets, o.turrets)
                    || !Arrays.equals(neighborUnitIds, o.neighborUnitIds)
                    || neighborDists.length != o.neighborDists.length) {
                return false;
            }
            for (int i = 0; i < neighborDists.length; i++) {
                if (!floatEq(neighborDists[i], o.neighborDists[i])) {
                    return false;
                }
            }
            return true;
        }

        @Override
        public int hashCode() {
            int h = (int) (unitId ^ (unitId >>> 32));
            h = 31 * h + (separationDirty ? 1 : 0);
            h = 31 * h + Arrays.hashCode(turrets);
            h = 31 * h + Float.floatToIntBits(targetScanTimer);
            h = 31 * h + Float.floatToIntBits(stuckTimer);
            h = 31 * h + (firstTickInit ? 1 : 0);
            h = 31 * h + neighborNextMs;
            h = 31 * h + Arrays.hashCode(neighborUnitIds);
            return h;
        }

        @Override
        public String toString() {
            return "UnitRt{id=" + unitId + ",sepDirty=" + separationDirty
                    + ",turrets=" + Arrays.toString(turrets)
                    + ",scanT=" + targetScanTimer + ",stuckT=" + stuckTimer
                    + ",firstInit=" + firstTickInit
                    + ",nbActive=" + neighborActive + ",nbNext=" + neighborNextMs
                    + ",nbCount=" + neighborUnitIds.length + "}";
        }
    }

    /** Preserves Tree scale & sprite frame clobbered by RW's Tree deserialization method. */
    public static final class TreeVisualSnapshot {
        public final long unitId;
        public final float scale;
        public final int frameY;

        public TreeVisualSnapshot(long unitId, float scale, int frameY) {
            this.unitId = unitId;
            this.scale = scale;
            this.frameY = frameY;
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) {
                return true;
            }
            if (!(obj instanceof TreeVisualSnapshot)) {
                return false;
            }
            TreeVisualSnapshot o = (TreeVisualSnapshot) obj;
            return unitId == o.unitId && floatEq(scale, o.scale) && frameY == o.frameY;
        }

        @Override
        public int hashCode() {
            int h = (int) (unitId ^ (unitId >>> 32));
            h = 31 * h + Float.floatToIntBits(scale);
            h = 31 * h + frameY;
            return h;
        }
    }

    /** PathEngine movement cost-layer rebuild scheduling metadata. */
    public static final class CostLayerSnapshot {
        public final int movementTypeOrdinal;
        public final int lastRebuildTick;
        public final int skipCount;
        public final boolean skipPending;
        public final boolean dirty;
        public final int rebuildCount;

        public CostLayerSnapshot(
                int movementTypeOrdinal,
                int lastRebuildTick,
                int skipCount,
                boolean skipPending,
                boolean dirty,
                int rebuildCount) {
            this.movementTypeOrdinal = movementTypeOrdinal;
            this.lastRebuildTick = lastRebuildTick;
            this.skipCount = skipCount;
            this.skipPending = skipPending;
            this.dirty = dirty;
            this.rebuildCount = rebuildCount;
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) {
                return true;
            }
            if (!(obj instanceof CostLayerSnapshot)) {
                return false;
            }
            CostLayerSnapshot o = (CostLayerSnapshot) obj;
            return movementTypeOrdinal == o.movementTypeOrdinal
                    && lastRebuildTick == o.lastRebuildTick
                    && skipCount == o.skipCount
                    && skipPending == o.skipPending
                    && dirty == o.dirty
                    && rebuildCount == o.rebuildCount;
        }

        @Override
        public int hashCode() {
            int h = movementTypeOrdinal;
            h = 31 * h + lastRebuildTick;
            h = 31 * h + skipCount;
            h = 31 * h + (skipPending ? 1 : 0);
            h = 31 * h + (dirty ? 1 : 0);
            h = 31 * h + rebuildCount;
            return h;
        }

        @Override
        public String toString() {
            return "Layer{moveType=" + movementTypeOrdinal + ",rebuildTick=" + lastRebuildTick + ",skips=" + skipCount
                    + ",skipPending=" + skipPending + ",dirty=" + dirty + ",rebuilds=" + rebuildCount + "}";
        }
    }

    /** Complete pure-data snapshot of a single in-flight or ready-to-consume PathRequest. */
    public static final class PathRequestSnapshot {
        public final int id;
        public final int createdTick;
        public final short startX;
        public final short startY;
        public final Float startDir;
        public final boolean startFlag;
        public final short endX;
        public final short endY;
        public final short endRadius;
        public final int movementTypeOrdinal;
        public final boolean pFlag;
        public final int qInt;
        public final boolean lowPriority;
        public final float initialDelay;
        public final float remainingDelay;
        public final boolean ready;
        public final boolean started;
        public final boolean cancelled;
        /** Packed (x0, y0, x1, y1, ...) tile coordinates, or {@code null} when unsolved. */
        public final short[] solvedPathCoords;

        public PathRequestSnapshot(
                int id,
                int createdTick,
                short startX,
                short startY,
                Float startDir,
                boolean startFlag,
                short endX,
                short endY,
                short endRadius,
                int movementTypeOrdinal,
                boolean pFlag,
                int qInt,
                boolean lowPriority,
                float initialDelay,
                float remainingDelay,
                boolean ready,
                boolean started,
                boolean cancelled,
                short[] solvedPathCoords) {
            this.id = id;
            this.createdTick = createdTick;
            this.startX = startX;
            this.startY = startY;
            this.startDir = startDir;
            this.startFlag = startFlag;
            this.endX = endX;
            this.endY = endY;
            this.endRadius = endRadius;
            this.movementTypeOrdinal = movementTypeOrdinal;
            this.pFlag = pFlag;
            this.qInt = qInt;
            this.lowPriority = lowPriority;
            this.initialDelay = initialDelay;
            this.remainingDelay = remainingDelay;
            this.ready = ready;
            this.started = started;
            this.cancelled = cancelled;
            this.solvedPathCoords = solvedPathCoords;
        }

        public int estimateBytes() {
            return 112 + (solvedPathCoords != null ? (24 + solvedPathCoords.length * 2) : 0);
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) {
                return true;
            }
            if (!(obj instanceof PathRequestSnapshot)) {
                return false;
            }
            PathRequestSnapshot o = (PathRequestSnapshot) obj;
            boolean dirEq = (startDir == null && o.startDir == null)
                    || (startDir != null && o.startDir != null
                    && Float.floatToIntBits(startDir.floatValue()) == Float.floatToIntBits(o.startDir.floatValue()));
            return id == o.id
                    && createdTick == o.createdTick
                    && startX == o.startX
                    && startY == o.startY
                    && dirEq
                    && startFlag == o.startFlag
                    && endX == o.endX
                    && endY == o.endY
                    && endRadius == o.endRadius
                    && movementTypeOrdinal == o.movementTypeOrdinal
                    && pFlag == o.pFlag
                    && qInt == o.qInt
                    && lowPriority == o.lowPriority
                    && floatEq(initialDelay, o.initialDelay)
                    && floatEq(remainingDelay, o.remainingDelay)
                    && ready == o.ready
                    && started == o.started
                    && cancelled == o.cancelled
                    && Arrays.equals(solvedPathCoords, o.solvedPathCoords);
        }

        @Override
        public int hashCode() {
            int h = id;
            h = 31 * h + createdTick;
            h = 31 * h + startX;
            h = 31 * h + startY;
            h = 31 * h + endX;
            h = 31 * h + endY;
            h = 31 * h + Float.floatToIntBits(remainingDelay);
            h = 31 * h + (ready ? 1 : 0);
            h = 31 * h + Arrays.hashCode(solvedPathCoords);
            return h;
        }

        @Override
        public String toString() {
            return "PathReq{id=" + id + ",createdTick=" + createdTick + ",delay=" + remainingDelay + ",ready=" + ready
                    + ",nodes=" + (solvedPathCoords != null ? (solvedPathCoords.length / 2) : -1) + "}";
        }
    }

    /** Associates a unit's persistent object ID to an index in {@link PathStateSnapshot#requests}. */
    public static final class UnitPathBinding {
        public final long unitId;
        public final int requestIndex;

        public UnitPathBinding(long unitId, int requestIndex) {
            this.unitId = unitId;
            this.requestIndex = requestIndex;
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) {
                return true;
            }
            if (!(obj instanceof UnitPathBinding)) {
                return false;
            }
            UnitPathBinding o = (UnitPathBinding) obj;
            return unitId == o.unitId && requestIndex == o.requestIndex;
        }

        @Override
        public int hashCode() {
            return 31 * (int) (unitId ^ (unitId >>> 32)) + requestIndex;
        }

        @Override
        public String toString() {
            return "UnitPath{unitId=" + unitId + ",reqIdx=" + requestIndex + "}";
        }
    }

    /** Complete in-flight PathEngine + unit path-request binding snapshot. */
    public static final class PathStateSnapshot {
        public static final PathStateSnapshot EMPTY = new PathStateSnapshot(
                0,
                new CostLayerSnapshot[0],
                new PathRequestSnapshot[0],
                new int[0],
                new UnitPathBinding[0]);

        public final int nextRequestId;
        public final CostLayerSnapshot[] costLayers;
        public final PathRequestSnapshot[] requests;
        public final int[] inFlightIndices;
        public final UnitPathBinding[] unitBindings;

        public PathStateSnapshot(
                int nextRequestId,
                CostLayerSnapshot[] costLayers,
                PathRequestSnapshot[] requests,
                int[] inFlightIndices,
                UnitPathBinding[] unitBindings) {
            this.nextRequestId = nextRequestId;
            this.costLayers = costLayers != null ? costLayers : new CostLayerSnapshot[0];
            this.requests = requests != null ? requests : new PathRequestSnapshot[0];
            this.inFlightIndices = inFlightIndices != null ? inFlightIndices : new int[0];
            this.unitBindings = unitBindings != null ? unitBindings : new UnitPathBinding[0];
        }

        public int estimateBytes() {
            int bytes = 80 + costLayers.length * 40 + inFlightIndices.length * 4 + unitBindings.length * 32;
            for (int i = 0; i < requests.length; i++) {
                bytes += requests[i].estimateBytes();
            }
            return bytes;
        }

        void appendDiff(StringBuilder sb, PathStateSnapshot other) {
            SavestateSidecar.checkInt(sb, "pathNextId", this.nextRequestId, other.nextRequestId);
            if (!Arrays.equals(this.costLayers, other.costLayers)) {
                SavestateSidecar.appendDiff(sb, "pathCostLayers", Arrays.toString(this.costLayers), Arrays.toString(other.costLayers));
            }
            if (!Arrays.equals(this.inFlightIndices, other.inFlightIndices)) {
                SavestateSidecar.appendDiff(sb, "pathInFlightIndices", Arrays.toString(this.inFlightIndices), Arrays.toString(other.inFlightIndices));
            }
            if (!Arrays.equals(this.unitBindings, other.unitBindings)) {
                SavestateSidecar.appendDiff(sb, "pathUnitBindings", Arrays.toString(this.unitBindings), Arrays.toString(other.unitBindings));
            }
            if (!Arrays.equals(this.requests, other.requests)) {
                SavestateSidecar.appendDiff(sb, "pathRequests", Arrays.toString(this.requests), Arrays.toString(other.requests));
            }
        }
    }

    /** Exact unit bucket ordering and max radius for a single non-empty 32x32 spatial-index cell. */
    public static final class GeoCellSnapshot {
        public final short cellIndex;
        public final float maxRadius;
        public final long[] unitIds;

        public GeoCellSnapshot(short cellIndex, float maxRadius, long[] unitIds) {
            this.cellIndex = cellIndex;
            this.maxRadius = maxRadius;
            this.unitIds = unitIds != null ? unitIds : new long[0];
        }

        public int estimateBytes() {
            return 32 + unitIds.length * 8;
        }

        @Override
        public boolean equals(Object o) {
            if (!(o instanceof GeoCellSnapshot)) {
                return false;
            }
            GeoCellSnapshot other = (GeoCellSnapshot) o;
            return this.cellIndex == other.cellIndex
                    && Float.floatToIntBits(this.maxRadius) == Float.floatToIntBits(other.maxRadius)
                    && Arrays.equals(this.unitIds, other.unitIds);
        }

        @Override
        public int hashCode() {
            return (cellIndex * 31) ^ Arrays.hashCode(unitIds);
        }

        @Override
        public String toString() {
            return "GeoCell{x=" + (cellIndex >> 5) + ",y=" + (cellIndex & 31)
                    + ",maxR=" + maxRadius + ",units=" + Arrays.toString(unitIds) + "}";
        }
    }

    /** Unserialized ballistic velocity & wobble phase fields on live Projectile instances. */
    public static final class ProjectileExtraSnapshot {
        public final long projId;
        public final float velX;
        public final float velY;
        public final float velZ;
        public final float wobblePhase;

        public ProjectileExtraSnapshot(long projId, float velX, float velY, float velZ, float wobblePhase) {
            this.projId = projId;
            this.velX = velX;
            this.velY = velY;
            this.velZ = velZ;
            this.wobblePhase = wobblePhase;
        }

        @Override
        public boolean equals(Object o) {
            if (!(o instanceof ProjectileExtraSnapshot)) {
                return false;
            }
            ProjectileExtraSnapshot other = (ProjectileExtraSnapshot) o;
            return this.projId == other.projId
                    && Float.floatToIntBits(this.velX) == Float.floatToIntBits(other.velX)
                    && Float.floatToIntBits(this.velY) == Float.floatToIntBits(other.velY)
                    && Float.floatToIntBits(this.velZ) == Float.floatToIntBits(other.velZ)
                    && Float.floatToIntBits(this.wobblePhase) == Float.floatToIntBits(other.wobblePhase);
        }

        @Override
        public int hashCode() {
            return (int) (projId ^ (projId >>> 32));
        }

        @Override
        public String toString() {
            return "Proj{id=" + projId + ",v=(" + velX + "," + velY + "," + velZ + "),wob=" + wobblePhase + "}";
        }
    }
}
