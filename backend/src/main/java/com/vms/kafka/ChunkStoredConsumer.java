package com.vms.kafka;

import com.vms.domain.RecordingChunk;
import com.vms.repo.RecordingChunkRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Profile;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;

/**
 * Consumer A from the agreed pipeline: persists chunk metadata to the
 * partitioned camera_records table. The (camera_id, start_time) PK acts as the
 * duplicate safety net for Kafka at-least-once delivery.
 *
 * Consumer B (async H.264 -> H.265 transcode, replacing file_path in place)
 * subscribes to the same topic with a different group id — see transcoder module.
 */
@Component
@Profile("!uploader")
@RequiredArgsConstructor
@Slf4j
public class ChunkStoredConsumer {

    private final RecordingChunkRepository repo;

    @KafkaListener(topics = "${vms.topics.chunk-stored}", groupId = "vms-metadata-writer")
    public void onChunkStored(Events.ChunkStored ev) {
        RecordingChunk c = new RecordingChunk();
        c.setCameraId(ev.cameraId());
        c.setStartTime(OffsetDateTime.ofInstant(Instant.ofEpochSecond(ev.startTimeEpochSec()), ZoneOffset.UTC));
        c.setDurationMs(ev.durationMs());
        c.setFilePath(ev.objectKey());
        c.setCodec(ev.codec());
        c.setSizeBytes(ev.sizeBytes());
        c.setNodeId(ev.nodeId());
        try {
            repo.save(c);
            log.info("chunk persisted cam={} start={} dur={}ms", ev.cameraId(), c.getStartTime(), ev.durationMs());
        } catch (DataIntegrityViolationException dup) {
            log.debug("duplicate chunk ignored cam={} start={}", ev.cameraId(), c.getStartTime());
        }
    }
}
