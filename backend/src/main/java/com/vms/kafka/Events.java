package com.vms.kafka;

/** Kafka event payloads (JSON-serialized). Keyed by cameraId for ordering per camera. */
public final class Events {

    /** Emitted by the backend when ZLM fires on_record_mp4 (a 20-min chunk closed on local disk). */
    public record ChunkRecorded(
            long cameraId,
            String nodeId,
            String localFilePath,     // path inside the zlm-origin pod
            long startTimeEpochSec,
            long durationMs,
            long sizeBytes
    ) {}

    /** Emitted by the uploader sidecar once the chunk is durably in MinIO. */
    public record ChunkStored(
            long cameraId,
            String nodeId,
            String objectKey,         // MinIO object key, e.g. cam42/2026/06/12/1718180400.mp4
            long startTimeEpochSec,
            long durationMs,
            long sizeBytes,
            String codec              // h264 now; transcoder replaces with h265 later
    ) {}

    /** Camera lifecycle events for audit/UI. */
    public record CameraEvent(long cameraId, String type, String nodeId, long atEpochMs) {}

    private Events() {}
}
