package rwtas.savestate;

/**
 * Immutable in-RAM savestate combining RW's compressed {@code GameSaver} payload
 * with the full {@link SavestateSidecar}.
 */
public final class Savestate {

    private final byte[] saveBytes;
    private final SavestateSidecar sidecar;
    private final String mapPath;
    private final long capturedAtWallMs;
    private final long captureLatencyNanos;

    public Savestate(
            byte[] saveBytes,
            SavestateSidecar sidecar,
            String mapPath,
            long capturedAtWallMs,
            long captureLatencyNanos) {
        if (saveBytes == null || saveBytes.length == 0) {
            throw new IllegalArgumentException("saveBytes must be non-empty");
        }
        if (sidecar == null) {
            throw new IllegalArgumentException("sidecar must not be null");
        }
        this.saveBytes = saveBytes.clone();
        this.sidecar = sidecar;
        this.mapPath = mapPath != null ? mapPath : "";
        this.capturedAtWallMs = capturedAtWallMs;
        this.captureLatencyNanos = Math.max(0L, captureLatencyNanos);
    }

    /** Returns a defensive copy of the compressed {@code GameSaver} byte array. */
    public byte[] getSaveBytes() {
        return saveBytes.clone();
    }

    public SavestateSidecar getSidecar() {
        return sidecar;
    }

    public String getMapPath() {
        return mapPath;
    }

    public int getTick() {
        return sidecar.tick;
    }

    public int getIgtMs() {
        return sidecar.igtMs;
    }

    public long getCapturedAtWallMs() {
        return capturedAtWallMs;
    }

    public long getCaptureLatencyNanos() {
        return captureLatencyNanos;
    }

    public double getCaptureLatencyMs() {
        return captureLatencyNanos / 1_000_000.0;
    }

    public int getSaveByteCount() {
        return saveBytes.length;
    }

    /** Estimated total JVM heap bytes occupied by this savestate for Greenzone memory budgeting. */
    public int getEstimatedTotalBytes() {
        return saveBytes.length + sidecar.estimateBytes() + 256;
    }
}
