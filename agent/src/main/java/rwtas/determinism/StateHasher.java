package rwtas.determinism;

import rwtas.bridge.EngineBridge;
import rwtas.savestate.SavestateSidecar;

import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * Computes reproducible SHA-256 state hashes from RW's in-RAM GameSaver stream plus
 * deterministic TAS sidecar metadata (including full {@link SavestateSidecar} digest)
 * for Section 6 verification checks.
 */
public final class StateHasher {

    private static final char[] HEX = "0123456789abcdef".toCharArray();

    private StateHasher() {
    }

    public static Snapshot capture(Object engine, TasRng rng) {
        int tick = EngineBridge.getTick(engine);
        int igtMs = EngineBridge.getIgtMs(engine);
        int seed = EngineBridge.getGlobalSeed(engine);
        int corpseCounter = EngineBridge.getCorpseCounter(engine);
        long replayChecksum = EngineBridge.getReplayChecksum(engine);
        long rngState = rng != null ? rng.getState() : 0L;
        long rngCalls = rng != null ? rng.getCallCount() : 0L;

        byte[] saveBytes = EngineBridge.captureInMemorySaveBytes(engine, true);
        if (saveBytes == null) {
            saveBytes = new byte[0];
        }
        String saveSha256 = sha256Hex(saveBytes);
        SavestateSidecar sidecar = engine != null ? EngineBridge.captureSidecar(engine, rng) : null;
        String combinedSha256 = computeCombinedSha256(
                tick, igtMs, seed, corpseCounter, replayChecksum, rngState, rngCalls, saveBytes, sidecar);

        return new Snapshot(
                tick,
                igtMs,
                seed,
                corpseCounter,
                replayChecksum,
                rngState,
                rngCalls,
                saveBytes.length,
                saveSha256,
                combinedSha256);
    }

    /**
     * Pure deterministic hash combiner binding scalar tick/seed/RNG metadata, serialized
     * {@code GameSaver} bytes, and the full {@link SavestateSidecar} digest (when non-null).
     */
    public static String computeCombinedSha256(
            int tick,
            int igtMs,
            int seed,
            int corpseCounter,
            long replayChecksum,
            long rngState,
            long rngCalls,
            byte[] saveBytes,
            SavestateSidecar sidecar) {
        MessageDigest md = newSha256();
        ByteBuffer header = ByteBuffer.allocate(40);
        header.putInt(tick);
        header.putInt(igtMs);
        header.putInt(seed);
        header.putInt(corpseCounter);
        header.putLong(replayChecksum);
        header.putLong(rngState);
        header.putLong(rngCalls);
        md.update(header.array());
        if (saveBytes != null && saveBytes.length > 0) {
            md.update(saveBytes);
        }
        if (sidecar != null) {
            md.update((byte) 1);
            md.update(sidecar.computeSha256Digest());
        } else {
            md.update((byte) 0);
        }
        return toHex(md.digest());
    }

    public static String sha256Hex(byte[] data) {
        MessageDigest md = newSha256();
        md.update(data);
        return toHex(md.digest());
    }

    private static MessageDigest newSha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private static String toHex(byte[] bytes) {
        char[] out = new char[bytes.length * 2];
        for (int i = 0; i < bytes.length; i++) {
            int v = bytes[i] & 0xFF;
            out[i * 2] = HEX[v >>> 4];
            out[i * 2 + 1] = HEX[v & 0x0F];
        }
        return new String(out);
    }

    public static final class Snapshot {
        public final int tick;
        public final int igtMs;
        public final int globalSeed;
        public final int corpseCounter;
        public final long replayChecksum;
        public final long rngState;
        public final long rngCalls;
        public final int saveByteCount;
        public final String saveSha256;
        public final String combinedSha256;

        public Snapshot(
                int tick,
                int igtMs,
                int globalSeed,
                int corpseCounter,
                long replayChecksum,
                long rngState,
                long rngCalls,
                int saveByteCount,
                String saveSha256,
                String combinedSha256) {
            this.tick = tick;
            this.igtMs = igtMs;
            this.globalSeed = globalSeed;
            this.corpseCounter = corpseCounter;
            this.replayChecksum = replayChecksum;
            this.rngState = rngState;
            this.rngCalls = rngCalls;
            this.saveByteCount = saveByteCount;
            this.saveSha256 = saveSha256;
            this.combinedSha256 = combinedSha256;
        }

        public String toSummaryLine() {
            return "tick=" + tick
                    + " igtMs=" + igtMs
                    + " seed=" + globalSeed
                    + " corpse=" + corpseCounter
                    + " replayCs=" + replayChecksum
                    + " rngState=" + Long.toHexString(rngState)
                    + " rngCalls=" + rngCalls
                    + " saveBytes=" + saveByteCount
                    + " saveSha256=" + saveSha256
                    + " combinedSha256=" + combinedSha256;
        }
    }
}
