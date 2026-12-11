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
        try {
            Object pathEngine = RwHandles.pathEngineField.get(engine);
            if (pathEngine != null && RwHandles.pathAsyncEnabledField.getBoolean(pathEngine)) {
                RwHandles.pathAsyncEnabledField.setBoolean(pathEngine, false);
                TasLogger.info("PathEngine switched to synchronous solver mode (zero async thread races).");
            }
        } catch (Throwable t) {
            TasLogger.error("Failed to switch PathEngine to synchronous mode", t);
        }
    }

    static void resetPathRequestIdCounter() {
        if (!RwHandles.initialized || RwHandles.pathReqNextIdField == null) {
            return;
        }
        try {
            RwHandles.pathReqNextIdField.setInt(null, 0);
        } catch (Throwable t) {
            TasLogger.error("Failed to reset PathRequest ID counter", t);
        }
    }

    static SavestateSidecar.PathStateSnapshot capturePathState(Object engine) throws Throwable {
        Object pathEngine = RwHandles.pathEngineField.get(engine);
        if (pathEngine == null) {
            return SavestateSidecar.PathStateSnapshot.EMPTY;
        }
        int nextReqId = RwHandles.pathReqNextIdField.getInt(null);
        List<SavestateSidecar.CostLayerSnapshot> layerList = captureCostLayers(pathEngine);

        Map<Object, Integer> reqToIdx = new IdentityHashMap<Object, Integer>();
        List<SavestateSidecar.PathRequestSnapshot> reqSnapshots = new ArrayList<SavestateSidecar.PathRequestSnapshot>();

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
        Object pathEngine = RwHandles.pathEngineField.get(engine);
        if (pathEngine == null || pathState == null) {
            return;
        }
        restoreCostLayers(pathEngine, pathState.costLayers);

        Collection<Object> inFlight = (Collection<Object>) RwHandles.pathInFlightListField.get(pathEngine);
        if (inFlight != null) {
            inFlight.clear();
        }
        Collection<Object> pendingQueue = (Collection<Object>) RwHandles.pathPendingQueueField.get(pathEngine);
        if (pendingQueue != null) {
            pendingQueue.clear();
        }

        Object[] restoredReqs = reconstructPathRequests(pathEngine, pathState.requests);
        RwHandles.pathReqNextIdField.setInt(null, pathState.nextRequestId);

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
        Object layersArr = RwHandles.pathCostLayersField.get(pathEngine);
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
            Object ao = RwHandles.pathLayerMovementTypeField.get(layer);
            int aoOrd = (ao instanceof Enum) ? ((Enum<?>) ao).ordinal() : -1;
            layerList.add(new SavestateSidecar.CostLayerSnapshot(
                    aoOrd,
                    RwHandles.pathLayerLastRebuildTickField.getInt(layer),
                    RwHandles.pathLayerSkipCountField.getInt(layer),
                    RwHandles.pathLayerSkipPendingField.getBoolean(layer),
                    RwHandles.pathLayerDirtyField.getBoolean(layer),
                    RwHandles.pathLayerRebuildCountField.getInt(layer)));
        }
        return layerList;
    }

    private static int[] captureInFlightRequests(
            Object pathEngine,
            Map<Object, Integer> reqToIdx,
            List<SavestateSidecar.PathRequestSnapshot> reqSnapshots) throws Throwable {
        List<?> inFlight = (List<?>) RwHandles.pathInFlightListField.get(pathEngine);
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
        Object allObj = RwHandles.gameObjectAllListField.get(null);
        if (!(allObj instanceof List)) {
            return bindings;
        }
        List<?> allList = (List<?>) allObj;
        int n = allList.size();
        for (int i = 0; i < n; i++) {
            Object obj = allList.get(i);
            if (obj != null && RwHandles.orderableUnitClass.isInstance(obj)) {
                Object activeReq = RwHandles.unitActivePathRequestField.get(obj);
                if (activeReq != null) {
                    int idx = registerPathRequest(activeReq, reqToIdx, reqSnapshots);
                    long unitId = RwHandles.gameObjectIdField.getLong(obj);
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
        if (req.getClass() != RwHandles.pathRequestClass) {
            TasLogger.warn("Unexpected PathRequest subclass encountered during savestate capture: "
                    + req.getClass().getName());
        }
        int idx = reqSnapshots.size();
        reqToIdx.put(req, Integer.valueOf(idx));

        Object ao = RwHandles.pathReqMovementTypeField.get(req);
        int aoOrd = (ao instanceof Enum) ? ((Enum<?>) ao).ordinal() : -1;

        short[] coords = null;
        Object solvedObj = RwHandles.pathReqSolvedNodesField.get(req);
        if (solvedObj instanceof List) {
            List<?> nodes = (List<?>) solvedObj;
            coords = new short[nodes.size() * 2];
            int p = 0;
            for (Object node : nodes) {
                coords[p++] = RwHandles.pathNodeXField.getShort(node);
                coords[p++] = RwHandles.pathNodeYField.getShort(node);
            }
        }

        reqSnapshots.add(new SavestateSidecar.PathRequestSnapshot(
                RwHandles.pathReqIdField.getInt(req),
                RwHandles.pathReqCreatedTickField.getInt(req),
                RwHandles.pathReqStartXField.getShort(req),
                RwHandles.pathReqStartYField.getShort(req),
                (Float) RwHandles.pathReqStartDirField.get(req),
                RwHandles.pathReqStartFlagField.getBoolean(req),
                RwHandles.pathReqEndXField.getShort(req),
                RwHandles.pathReqEndYField.getShort(req),
                RwHandles.pathReqEndRadiusField.getShort(req),
                aoOrd,
                RwHandles.pathReqPFlagField.getBoolean(req),
                RwHandles.pathReqQIntField.getInt(req),
                RwHandles.pathReqLowPriorityField.getBoolean(req),
                RwHandles.pathReqInitialDelayField.getFloat(req),
                RwHandles.pathReqRemainingDelayField.getFloat(req),
                RwHandles.pathReqReadyField.getBoolean(req),
                RwHandles.pathReqStartedField.getBoolean(req),
                RwHandles.pathReqCancelledField.getBoolean(req),
                coords));
        return idx;
    }

    private static void restoreCostLayers(
            Object pathEngine,
            SavestateSidecar.CostLayerSnapshot[] costLayers) throws Throwable {
        Object layersArr = RwHandles.pathCostLayersField.get(pathEngine);
        if (layersArr == null || costLayers.length == 0) {
            return;
        }
        Map<Integer, SavestateSidecar.CostLayerSnapshot> byOrd = new HashMap<Integer, SavestateSidecar.CostLayerSnapshot>();
        for (SavestateSidecar.CostLayerSnapshot snap : costLayers) {
            byOrd.put(Integer.valueOf(snap.movementTypeOrdinal), snap);
        }
        int len = Array.getLength(layersArr);
        for (int i = 0; i < len; i++) {
            Object layer = Array.get(layersArr, i);
            if (layer == null) {
                continue;
            }
            Object ao = RwHandles.pathLayerMovementTypeField.get(layer);
            int aoOrd = (ao instanceof Enum) ? ((Enum<?>) ao).ordinal() : -1;
            SavestateSidecar.CostLayerSnapshot snap = byOrd.get(Integer.valueOf(aoOrd));
            if (snap != null) {
                RwHandles.pathLayerLastRebuildTickField.setInt(layer, snap.lastRebuildTick);
                RwHandles.pathLayerSkipCountField.setInt(layer, snap.skipCount);
                RwHandles.pathLayerSkipPendingField.setBoolean(layer, snap.skipPending);
                RwHandles.pathLayerDirtyField.setBoolean(layer, snap.dirty);
                RwHandles.pathLayerRebuildCountField.setInt(layer, snap.rebuildCount);
            }
        }
    }

    private static Object[] reconstructPathRequests(
            Object pathEngine,
            SavestateSidecar.PathRequestSnapshot[] requests) throws Throwable {
        Object[] restoredReqs = new Object[requests.length];
        for (int i = 0; i < requests.length; i++) {
            SavestateSidecar.PathRequestSnapshot snap = requests[i];
            Object req = RwHandles.pathRequestCtor.newInstance(pathEngine, Boolean.FALSE);
            RwHandles.pathReqIdField.setInt(req, snap.id);
            RwHandles.pathReqCreatedTickField.setInt(req, snap.createdTick);
            RwHandles.pathReqStartXField.setShort(req, snap.startX);
            RwHandles.pathReqStartYField.setShort(req, snap.startY);
            RwHandles.pathReqStartDirField.set(req, snap.startDir);
            RwHandles.pathReqStartFlagField.setBoolean(req, snap.startFlag);
            RwHandles.pathReqEndXField.setShort(req, snap.endX);
            RwHandles.pathReqEndYField.setShort(req, snap.endY);
            RwHandles.pathReqEndRadiusField.setShort(req, snap.endRadius);
            Object aoVal = (RwHandles.movementTypeConstants != null
                    && snap.movementTypeOrdinal >= 0
                    && snap.movementTypeOrdinal < RwHandles.movementTypeConstants.length)
                    ? RwHandles.movementTypeConstants[snap.movementTypeOrdinal]
                    : null;
            RwHandles.pathReqMovementTypeField.set(req, aoVal);
            RwHandles.pathReqPFlagField.setBoolean(req, snap.pFlag);
            RwHandles.pathReqQIntField.setInt(req, snap.qInt);
            RwHandles.pathReqLowPriorityField.setBoolean(req, snap.lowPriority);
            RwHandles.pathReqInitialDelayField.setFloat(req, snap.initialDelay);
            RwHandles.pathReqRemainingDelayField.setFloat(req, snap.remainingDelay);
            RwHandles.pathReqReadyField.setBoolean(req, snap.ready);
            RwHandles.pathReqStartedField.setBoolean(req, snap.started);
            RwHandles.pathReqCancelledField.setBoolean(req, snap.cancelled);
            if (snap.solvedPathCoords != null) {
                List<Object> nodes = new LinkedList<Object>();
                for (int p = 0; p + 1 < snap.solvedPathCoords.length; p += 2) {
                    nodes.add(RwHandles.pathNodeCtor.newInstance(
                            Short.valueOf(snap.solvedPathCoords[p]),
                            Short.valueOf(snap.solvedPathCoords[p + 1])));
                }
                RwHandles.pathReqSolvedNodesField.set(req, nodes);
            } else {
                RwHandles.pathReqSolvedNodesField.set(req, null);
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
        Object allObj = RwHandles.gameObjectAllListField.get(null);
        if (!(allObj instanceof List)) {
            return;
        }
        List<?> allList = (List<?>) allObj;
        int n = allList.size();
        for (int i = 0; i < n; i++) {
            Object obj = allList.get(i);
            if (obj != null && RwHandles.orderableUnitClass.isInstance(obj)) {
                Object req = unitToReq != null
                        ? unitToReq.get(Long.valueOf(RwHandles.gameObjectIdField.getLong(obj)))
                        : null;
                RwHandles.unitActivePathRequestField.set(obj, req);
            }
        }
    }
}
