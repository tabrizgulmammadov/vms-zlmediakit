package com.vms.repo;

import com.vms.domain.RecordingChunk;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.time.OffsetDateTime;
import java.util.List;

public interface RecordingChunkRepository extends JpaRepository<RecordingChunk, RecordingChunk.Key> {

    @Query("""
        select r from RecordingChunk r
        where r.cameraId = ?1 and r.deletedAt is null
          and r.startTime < ?3
          and r.startTime >= ?2
        order by r.startTime asc
        """)
    List<RecordingChunk> findRange(Long cameraId, OffsetDateTime from, OffsetDateTime to);
}
