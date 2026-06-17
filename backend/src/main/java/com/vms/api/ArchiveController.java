package com.vms.api;

import com.vms.config.VmsProperties;
import com.vms.domain.RecordingChunk;
import com.vms.repo.RecordingChunkRepository;
import io.minio.GetPresignedObjectUrlArgs;
import io.minio.MinioClient;
import io.minio.errors.MinioException;
import io.minio.http.Method;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Profile;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.security.InvalidKeyException;
import java.security.NoSuchAlgorithmException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Archive access: lists recording chunks in a time range and returns presigned
 * MinIO URLs. Video bytes never flow through this server.
 */
@RestController
@RequestMapping("/api/archive")
@Profile("!uploader")
@RequiredArgsConstructor
@Slf4j
public class ArchiveController {

    private final RecordingChunkRepository chunks;
    private final MinioClient minio;
    private final VmsProperties props;

    public record ChunkDto(long cameraId, OffsetDateTime startTime, long durationMs,
                           String codec, Long sizeBytes, String url) {}

    @GetMapping("/{cameraId}")
    public List<ChunkDto> range(
            @PathVariable Long cameraId,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) OffsetDateTime from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) OffsetDateTime to) {
        return chunks.findRange(cameraId, from, to).stream()
                .map(c -> new ChunkDto(c.getCameraId(), c.getStartTime(), c.getDurationMs(),
                        c.getCodec(), c.getSizeBytes(), presign(c)))
                .toList();
    }

    private String presign(RecordingChunk c) {
        try {
            return minio.getPresignedObjectUrl(GetPresignedObjectUrlArgs.builder()
                    .method(Method.GET)
                    .bucket(props.minio().bucket())
                    .object(c.getFilePath())
                    .expiry(props.minio().presignMinutes(), TimeUnit.MINUTES)
                    .build());
        } catch (MinioException | IOException | InvalidKeyException | NoSuchAlgorithmException e) {
            log.error("presign failed for cam={} start={}: {}", c.getCameraId(), c.getStartTime(), e.getMessage());
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR,
                    "failed to generate archive URL");
        }
    }
}
