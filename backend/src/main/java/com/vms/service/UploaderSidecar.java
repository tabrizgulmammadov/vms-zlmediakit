package com.vms.service;

import com.vms.config.VmsProperties;
import com.vms.kafka.Events;
import io.minio.MinioClient;
import io.minio.UploadObjectArgs;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Service;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Sidecar inside each zlm-origin pod (SPRING_PROFILES_ACTIVE=uploader).
 * Shares /recordings volume with ZLM and uploads closed DVR chunks to MinIO.
 *
 * Flow: ZLM on_record_mp4 → backend → Kafka chunk-recorded (keyed by nodeId)
 *   → this sidecar (filters its own nodeId) → MinIO upload
 *   → Kafka chunk-stored (keyed by cameraId) → metadata writer → PostgreSQL
 */
@Service
@Profile("uploader")
@RequiredArgsConstructor
@Slf4j
public class UploaderSidecar {

    private static final DateTimeFormatter KEY_FMT =
            DateTimeFormatter.ofPattern("yyyy/MM/dd").withZone(ZoneOffset.UTC);
    private static final long KAFKA_PUBLISH_TIMEOUT_SEC = 30;

    private final MinioClient minio;
    private final KafkaTemplate<String, Object> kafka;
    private final VmsProperties props;

    @Value("${NODE_ID}")
    private String nodeId;

    @KafkaListener(topics = "${vms.topics.chunk-recorded}",
                   groupId = "uploader-${NODE_ID}")
    public void onChunkRecorded(Events.ChunkRecorded ev) throws Exception {
        if (!nodeId.equals(ev.nodeId())) return;

        Path file = Path.of(ev.localFilePath());
        if (!Files.exists(file)) {
            log.error("chunk file missing, skipping upload: {}", file);
            return;
        }

        String objectKey = "cam%d/%s/%d.mp4".formatted(
                ev.cameraId(),
                KEY_FMT.format(Instant.ofEpochSecond(ev.startTimeEpochSec())),
                ev.startTimeEpochSec());

        minio.uploadObject(UploadObjectArgs.builder()
                .bucket(props.minio().bucket())
                .object(objectKey)
                .filename(file.toString())
                .contentType("video/mp4")
                .build());

        try {
            kafka.send(props.topics().chunkStored(), String.valueOf(ev.cameraId()),
                    new Events.ChunkStored(ev.cameraId(), nodeId, objectKey,
                            ev.startTimeEpochSec(), ev.durationMs(), ev.sizeBytes(), "h264"))
                 .get(KAFKA_PUBLISH_TIMEOUT_SEC, TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            // The event may or may not have been published. Do NOT delete the local file —
            // Kafka redelivery will retry the entire flow. The upload to MinIO is idempotent.
            log.error("Kafka chunk-stored publish timed out; retaining local file for retry: {}", objectKey);
            return;
        }

        Files.deleteIfExists(file);
        log.info("uploaded + cleaned chunk cam={} -> {}", ev.cameraId(), objectKey);
    }
}
