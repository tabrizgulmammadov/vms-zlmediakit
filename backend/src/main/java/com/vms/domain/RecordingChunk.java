package com.vms.domain;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;

import java.io.Serializable;
import java.time.OffsetDateTime;
import java.util.Objects;

@Entity
@Table(name = "camera_records")
@IdClass(RecordingChunk.Key.class)
@Getter @Setter
public class RecordingChunk {

    @Id @Column(name = "camera_id")
    private Long cameraId;

    @Id @Column(name = "start_time")
    private OffsetDateTime startTime;

    @Column(name = "duration_ms", nullable = false)
    private long durationMs;

    /** Single field, replaced in place when async H.265 transcode completes. */
    @Column(name = "file_path", nullable = false)
    private String filePath;

    @Column(nullable = false)
    private String codec = "h264";

    @Column(name = "size_bytes")
    private Long sizeBytes;

    @Column(name = "node_id")
    private String nodeId;

    @Column(name = "created_at", updatable = false, insertable = false)
    private OffsetDateTime createdAt;
    @Column(name = "updated_at", insertable = false)
    private OffsetDateTime updatedAt;
    @Column(name = "deleted_at")
    private OffsetDateTime deletedAt;

    @Getter @Setter
    public static class Key implements Serializable {
        private Long cameraId;
        private OffsetDateTime startTime;
        public Key() {}
        public Key(Long cameraId, OffsetDateTime startTime) { this.cameraId = cameraId; this.startTime = startTime; }
        @Override public boolean equals(Object o) {
            return o instanceof Key k && Objects.equals(cameraId, k.cameraId) && Objects.equals(startTime, k.startTime);
        }
        @Override public int hashCode() { return Objects.hash(cameraId, startTime); }
    }
}
