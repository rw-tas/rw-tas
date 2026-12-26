package rwtas.determinism;

import org.junit.jupiter.api.Test;
import rwtas.savestate.SavestateSidecar;

import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StateHasherTest {

    private static SavestateSidecar makeSidecar(int corpseCounter, double credits, float fogTimer) {
        return new SavestateSidecar(
                120,
                1920,
                12345,
                999L,
                42L,
                corpseCounter,
                0.0f,
                1.0f,
                1.0f,
                1.0f,
                false,
                false,
                false,
                true,
                100,
                0,
                false,
                0.25f,
                new SavestateSidecar.TeamSnapshot[]{
                        new SavestateSidecar.TeamSnapshot(
                                0, credits, 1000.0, 0, -1L, 12.0f, -1, false, true, true, 5, 500, 4, null)
                },
                SavestateSidecar.PathStateSnapshot.EMPTY,
                new SavestateSidecar.UnitAiLinkSnapshot[0],
                new SavestateSidecar.UnitRuntimeSnapshot[0],
                new SavestateSidecar.TreeVisualSnapshot[0],
                new byte[0][],
                new long[]{1L, 2L},
                new SavestateSidecar.GeoCellSnapshot[0],
                1,
                fogTimer,
                new SavestateSidecar.ProjectileExtraSnapshot[0]);
    }

    @Test
    void combinedSha256BindsSavestateSidecarDeterministically() {
        byte[] saveBytes = new byte[]{1, 2, 3, 4, 5, 6, 7, 8};
        SavestateSidecar baseA = makeSidecar(3, 1250.5, 0.4f);
        SavestateSidecar baseB = makeSidecar(3, 1250.5, 0.4f);
        SavestateSidecar diffCorpse = makeSidecar(4, 1250.5, 0.4f);
        SavestateSidecar diffCredits = makeSidecar(3, 1250.75, 0.4f);
        SavestateSidecar diffFogTimer = makeSidecar(3, 1250.5, 0.8f);

        assertTrue(Arrays.equals(baseA.computeSha256Digest(), baseB.computeSha256Digest()));

        String hashA = StateHasher.computeCombinedSha256(
                120, 1920, 12345, 3, 777L, 999L, 42L, saveBytes, baseA);
        String hashB = StateHasher.computeCombinedSha256(
                120, 1920, 12345, 3, 777L, 999L, 42L, saveBytes, baseB);
        String hashNull = StateHasher.computeCombinedSha256(
                120, 1920, 12345, 3, 777L, 999L, 42L, saveBytes, null);
        String hashCorpse = StateHasher.computeCombinedSha256(
                120, 1920, 12345, 3, 777L, 999L, 42L, saveBytes, diffCorpse);
        String hashCredits = StateHasher.computeCombinedSha256(
                120, 1920, 12345, 3, 777L, 999L, 42L, saveBytes, diffCredits);
        String hashFog = StateHasher.computeCombinedSha256(
                120, 1920, 12345, 3, 777L, 999L, 42L, saveBytes, diffFogTimer);

        assertEquals(64, hashA.length());
        assertEquals(hashA, hashB, "Identical sidecars must produce identical combinedSha256");
        assertNotEquals(hashA, hashNull, "Presence of SavestateSidecar must affect combinedSha256");
        assertNotEquals(hashA, hashCorpse, "Sidecar corpseCounter diff must change combinedSha256");
        assertNotEquals(hashA, hashCredits, "Sidecar exactCredits diff must change combinedSha256");
        assertNotEquals(hashA, hashFog, "Sidecar mapFogRefreshTimer diff must change combinedSha256");
    }

    @Test
    void captureHandlesNullEngineGracefullyForOfflineTests() {
        TasRng rng = new TasRng(42L);
        rng.nextInt(10);
        StateHasher.Snapshot snap = StateHasher.capture(null, rng);
        assertNotNull(snap);
        assertEquals(0, snap.tick);
        assertEquals(64, snap.combinedSha256.length());
        assertEquals(64, snap.saveSha256.length());
        assertEquals(
                StateHasher.computeCombinedSha256(
                        0, 0, 0, 0, 0L, rng.getState(), rng.getCallCount(), new byte[0], null),
                snap.combinedSha256);
    }
}
