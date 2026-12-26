package rwtas.bridge;

import rwtas.core.TasLogger;
import rwtas.savestate.SavestateSidecar;

import java.lang.reflect.Array;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;

/**
 * Package-internal bridge for {@code PathEngine}, {@code PathCostLayer}, {@code PathRequest},
 * and {@code OrderableUnit} active path-request capture and restoration.
 */
final class PathSidecarBridge {

    private PathSidecarBridge() {
    }

    static void enforceSynchronousPathfinding(Object engine) {
        if (!CoreHandles.isReady() || !SidecarHandles.isReady() || engine == null) {
            return;
        }
        try {
            Object pathEngine = CoreHandles.pathEngineField.get(engine);
            if (pathEngine != null && SidecarHandles.pathAsyncEnabledField.getBoolean(pathEngine)) {
                SidecarHandles.pathAsyncEnabledField.setBoolean(pathEngine, false);
                TasLogger.info("PathEngine switched to synchronous solver mode (zero async thread races).");
            }
        } catch (Throwable t) {
            TasLogger.error("Failed to switch PathEngine to synchronous mode", t);
        }
    }

    static void resetPathRequestIdCounter() {
        if (!SidecarHandles.isReady() || SidecarHandles.pathReqNextIdField == null) {
            return;
        }
        try {
            SidecarHandles.pathReqNextIdField.setInt(null, 0);
        } catch (Throwable t) {
            TasLogger.error("Failed to reset PathRequest ID counter", t);
        }
    }

    static SavestateSidecar.PathStateSnapshot capturePathState(Object engine) throws Throwable {
        Object pathEngine = CoreHandles.pathEngineField.get(engine);
        if (pathEngine == null) {
            return SavestateSidecar.PathStateSnapshot.EMPTY;
        }
        int nextReqId = SidecarHandles.pathReqNextIdField.getInt(null);
        List<SavestateSidecar.CostLayerSnapshot> layerList = captureCostLayers(pathEngine);

        Map<Object, Integer> reqToIdx = new IdentityHashMap<Object, Integer>();
        List<SavestateSidecar.PathRequestSnapshot> reqSnapshots =
                new ArrayList<SavestateSidecar.PathRequestSnapshot>();

        int[] inFlightIndices = captureInFlightRequests(pathEngine, reqToIdx, reqSnapshots);
        List<SavestateSidecar.UnitPathBinding> bindings = captureUnitPathBindings(reqToIdx, reqSnapshots);

        return new SavestateSidecar.PathStateSnapshot(
                nextReqId,
                layerList.toArray(new SavestateSidecar.CostLayerSnapshot[layerList.size()]),
                reqSnapshots.toArray(new SavestateSidecar.PathRequestSnapshot[reqSnapshots.size()]),
                inFlightIndices,
                bindings.toArray(new SavestateSidecar.UnitPathBinding[bindings.size()]));
    }

    @SuppressWarnings("unchecked")
    static void restorePathState(Object engine, SavestateSidecar.PathStateSnapshot pathState) throws Throwable {
        Object pathEngine = CoreHandles.pathEngineField.get(engine);
        if (pathEngine == null || pathState == null) {
            return;
        }
        restoreCostLayers(pathEngine, pathState.costLayers);

        Collection<Object> inFlight = (Collection<Object>) SidecarHandles.pathInFlightListField.get(pathEngine);
        if (inFlight != null) {
            inFlight.clear();
        }
        Collection<Object> pendingQueue = (Collection<Object>) SidecarHandles.pathPendingQueueField.get(pathEngine);
        if (pendingQueue != null) {
            pendingQueue.clear();
        }

        Object[] restoredReqs = reconstructPathRequests(pathEngine, pathState.requests);
        SidecarHandles.pathReqNextIdField.setInt(null, pathState.nextRequestId);

        if (inFlight != null) {
            for (int idx : pathState.inFlightIndices) {
                if (idx >= 0 && idx < restoredReqs.length) {
                    inFlight.add(restoredReqs[idx]);
                }
            }
        }
        rebindUnitActivePathRequests(pathState.unitBindings, restoredReqs);
    }

    private static List<SavestateSidecar.CostLayerSnapshot> captureCostLayers(Object pathEngine) throws Throwable {
        Object layersArr = SidecarHandles.pathCostLayersField.get(pathEngine);
        List<SavestateSidecar.CostLayerSnapshot> layerList = new ArrayList<SavestateSidecar.CostLayerSnapshot>();
        if (layersArr == null) {
            return layerList;
        }
        int len = Array.getLength(layersArr);
        for (int i = 0; i < len; i++) {
            Object layer = Array.get(layersArr, i);
            if (layer == null) {
                continue;
            }
            Object ao = SidecarHandles.pathLayerMovementTypeField.get(layer);
            int aoOrd = (ao instanceof Enum) ? ((Enum<?>) ao).ordinal() : -1;
            layerList.add(new SavestateSidecar.CostLayerSnapshot(
                    aoOrd,
                    SidecarHandles.pathLayerLastRebuildTickField.getInt(layer),
                    SidecarHandles.pathLayerSkipCountField.getInt(layer),
                    SidecarHandles.pathLayerSkipPendingField.getBoolean(layer),
                    SidecarHandles.pathLayerDirtyField.getBoolean(layer),
                    SidecarHandles.pathLayerRebuildCountField.getInt(layer)));
        }
        return layerList;
    }

    private static int[] captureInFlightRequests(
            Object pathEngine,
            Map<Object, Integer> reqToIdx,
            List<SavestateSidecar.PathRequestSnapshot> reqSnapshots) throws Throwable {
        List<?> inFlight = (List<?>) SidecarHandles.pathInFlightListField.get(pathEngine);
        if (inFlight == null || inFlight.isEmpty()) {
            return new int[0];
        }
        int[] inFlightIndices = new int[inFlight.size()];
        int k = 0;
        for (Object req : inFlight) {
            if (req == null) {
                inFlightIndices[k++] = -1;
                continue;
            }
            inFlightIndices[k++] = registerPathRequest(req, reqToIdx, reqSnapshots);
        }
        return inFlightIndices;
    }

    private static List<SavestateSidecar.UnitPathBinding> captureUnitPathBindings(
            Map<Object, Integer> reqToIdx,
            List<SavestateSidecar.PathRequestSnapshot> reqSnapshots) throws Throwable {
        List<SavestateSidecar.UnitPathBinding> bindings = new ArrayList<SavestateSidecar.UnitPathBinding>();
        Object allObj = SidecarHandles.gameObjectAllListField.get(null);
        if (!(allObj instanceof List)) {
            return bindings;
        }
        List<?> allList = (List<?>) allObj;
        int n = allList.size();
        for (int i = 0; i < n; i++) {
            Object obj = allList.get(i);
            if (obj != null && CommandHandles.orderableUnitClass.isInstance(obj)) {
                Object activeReq = SidecarHandles.unitActivePathRequestField.get(obj);
                if (activeReq != null) {
                    int idx = registerPathRequest(activeReq, reqToIdx, reqSnapshots);
                    long unitId = CommandHandles.gameObjectIdField.getLong(obj);
                    bindings.add(new SavestateSidecar.UnitPathBinding(unitId, idx));
                }
            }
        }
        return bindings;
    }

    private static int registerPathRequest(
            Object req,
            Map<Object, Integer> reqToIdx,
            List<SavestateSidecar.PathRequestSnapshot> reqSnapshots) throws Throwable {
        Integer existing = reqToIdx.get(req);
        if (existing != null) {
            return existing.intValue();
        }
        if (req.getClass() != SidecarHandles.pathRequestClass) {
            TasLogger.warn("Unexpected PathRequest subclass encountered during savestate capture: "
                    + req.getClass().getName());
        }
        int idx = reqSnapshots.size();
        reqToIdx.put(req, Integer.valueOf(idx));

        Object ao = SidecarHandles.pathReqMovementTypeField.get(req);
        int aoOrd = (ao instanceof Enum) ? ((Enum<?>) ao).ordinal() : -1;

        short[] coords = null;
        Object solvedObj = SidecarHandles.pathReqSolvedNodesField.get(req);
        if (solvedObj instanceof List) {
            List<?> nodes = (List<?>) solvedObj;
            coords = new short[nodes.size() * 2];
            int p = 0;
            for (Object node : nodes) {
                coords[p++] = SidecarHandles.pathNodeXField.getShort(node);
                coords[p++] = SidecarHandles.pathNodeYField.getShort(node);
            }
        }

        reqSnapshots.add(new SavestateSidecar.PathRequestSnapshot(
                SidecarHandles.pathReqIdField.getInt(req),
                SidecarHandles.pathReqCreatedTickField.getInt(req),
                SidecarHandles.pathReqStartXField.getShort(req),
                SidecarHandles.pathReqStartYField.getShort(req),
                (Float) SidecarHandles.pathReqStartDirField.get(req),
                SidecarHandles.pathReqStartFlagField.getBoolean(req),
                SidecarHandles.pathReqEndXField.getShort(req),
                SidecarHandles.pathReqEndYField.getShort(req),
                SidecarHandles.pathReqEndRadiusField.getShort(req),
                aoOrd,
                SidecarHandles.pathReqPFlagField.getBoolean(req),
                SidecarHandles.pathReqQIntField.getInt(req),
                SidecarHandles.pathReqLowPriorityField.getBoolean(req),
                SidecarHandles.pathReqInitialDelayField.getFloat(req),
                SidecarHandles.pathReqRemainingDelayField.getFloat(req),
                SidecarHandles.pathReqReadyField.getBoolean(req),
                SidecarHandles.pathReqStartedField.getBoolean(req),
                SidecarHandles.pathReqCancelledField.getBoolean(req),
                coords));
        return idx;
    }

    private static void restoreCostLayers(
            Object pathEngine,
            SavestateSidecar.CostLayerSnapshot[] costLayers) throws Throwable {
        Object layersArr = SidecarHandles.pathCostLayersField.get(pathEngine);
        if (layersArr == null || costLayers.length == 0) {
            return;
        }
        Map<Integer, SavestateSidecar.CostLayerSnapshot> byOrd =
                new HashMap<Integer, SavestateSidecar.CostLayerSnapshot>();
        for (SavestateSidecar.CostLayerSnapshot snap : costLayers) {
            byOrd.put(Integer.valueOf(snap.movementTypeOrdinal), snap);
        }
        int len = Array.getLength(layersArr);
        for (int i = 0; i < len; i++) {
            Object layer = Array.get(layersArr, i);
            if (layer == null) {
                continue;
            }
            Object ao = SidecarHandles.pathLayerMovementTypeField.get(layer);
            int aoOrd = (ao instanceof Enum) ? ((Enum<?>) ao).ordinal() : -1;
            SavestateSidecar.CostLayerSnapshot snap = byOrd.get(Integer.valueOf(aoOrd));
            if (snap != null) {
                SidecarHandles.pathLayerLastRebuildTickField.setInt(layer, snap.lastRebuildTick);
                SidecarHandles.pathLayerSkipCountField.setInt(layer, snap.skipCount);
                SidecarHandles.pathLayerSkipPendingField.setBoolean(layer, snap.skipPending);
                SidecarHandles.pathLayerDirtyField.setBoolean(layer, snap.dirty);
                SidecarHandles.pathLayerRebuildCountField.setInt(layer, snap.rebuildCount);
            }
        }
    }

    private static Object[] reconstructPathRequests(
            Object pathEngine,
            SavestateSidecar.PathRequestSnapshot[] requests) throws Throwable {
        Object[] restoredReqs = new Object[requests.length];
        for (int i = 0; i < requests.length; i++) {
            SavestateSidecar.PathRequestSnapshot snap = requests[i];
            Object req = SidecarHandles.pathRequestCtor.newInstance(pathEngine, Boolean.FALSE);
            SidecarHandles.pathReqIdField.setInt(req, snap.id);
            SidecarHandles.pathReqCreatedTickField.setInt(req, snap.createdTick);
            SidecarHandles.pathReqStartXField.setShort(req, snap.startX);
            SidecarHandles.pathReqStartYField.setShort(req, snap.startY);
            SidecarHandles.pathReqStartDirField.set(req, snap.startDir);
            SidecarHandles.pathReqStartFlagField.setBoolean(req, snap.startFlag);
            SidecarHandles.pathReqEndXField.setShort(req, snap.endX);
            SidecarHandles.pathReqEndYField.setShort(req, snap.endY);
            SidecarHandles.pathReqEndRadiusField.setShort(req, snap.endRadius);
            Object aoVal = (SidecarHandles.movementTypeConstants != null
                    && snap.movementTypeOrdinal >= 0
                    && snap.movementTypeOrdinal < SidecarHandles.movementTypeConstants.length)
                    ? SidecarHandles.movementTypeConstants[snap.movementTypeOrdinal]
                    : null;
            SidecarHandles.pathReqMovementTypeField.set(req, aoVal);
            SidecarHandles.pathReqPFlagField.setBoolean(req, snap.pFlag);
            SidecarHandles.pathReqQIntField.setInt(req, snap.qInt);
            SidecarHandles.pathReqLowPriorityField.setBoolean(req, snap.lowPriority);
            SidecarHandles.pathReqInitialDelayField.setFloat(req, snap.initialDelay);
            SidecarHandles.pathReqRemainingDelayField.setFloat(req, snap.remainingDelay);
            SidecarHandles.pathReqReadyField.setBoolean(req, snap.ready);
            SidecarHandles.pathReqStartedField.setBoolean(req, snap.started);
            SidecarHandles.pathReqCancelledField.setBoolean(req, snap.cancelled);
            if (snap.solvedPathCoords != null) {
                List<Object> nodes = new LinkedList<Object>();
                for (int p = 0; p + 1 < snap.solvedPathCoords.length; p += 2) {
                    nodes.add(SidecarHandles.pathNodeCtor.newInstance(
                            Short.valueOf(snap.solvedPathCoords[p]),
                            Short.valueOf(snap.solvedPathCoords[p + 1])));
                }
                SidecarHandles.pathReqSolvedNodesField.set(req, nodes);
            } else {
                SidecarHandles.pathReqSolvedNodesField.set(req, null);
            }
            restoredReqs[i] = req;
        }
        return restoredReqs;
    }

    private static void rebindUnitActivePathRequests(
            SavestateSidecar.UnitPathBinding[] unitBindings,
            Object[] restoredReqs) throws Throwable {
        Map<Long, Object> unitToReq = null;
        if (unitBindings.length > 0) {
            unitToReq = new HashMap<Long, Object>(unitBindings.length * 2);
            for (SavestateSidecar.UnitPathBinding b : unitBindings) {
                if (b.requestIndex >= 0 && b.requestIndex < restoredReqs.length) {
                    unitToReq.put(Long.valueOf(b.unitId), restoredReqs[b.requestIndex]);
                }
            }
        }
        Object allObj = SidecarHandles.gameObjectAllListField.get(null);
        if (!(allObj instanceof List)) {
            return;
        }
        List<?> allList = (List<?>) allObj;
        int n = allList.size();
        for (int i = 0; i < n; i++) {
            Object obj = allList.get(i);
            if (obj != null && CommandHandles.orderableUnitClass.isInstance(obj)) {
                Object req = unitToReq != null
                        ? unitToReq.get(Long.valueOf(CommandHandles.gameObjectIdField.getLong(obj)))
                        : null;
                SidecarHandles.unitActivePathRequestField.set(obj, req);
            }
        }
    }
}
