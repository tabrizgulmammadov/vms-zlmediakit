package com.vms.repo;

import com.vms.domain.Camera;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.util.List;
import java.util.Optional;

public interface CameraRepository extends JpaRepository<Camera, Long> {

    @Query("select c from Camera c where c.deletedAt is null")
    List<Camera> findAllActive();

    @Query("select c from Camera c where c.deletedAt is null and c.enabled = true")
    List<Camera> findAllEnabled();

    @Query("select c from Camera c where c.deletedAt is null and c.id = ?1")
    Optional<Camera> findActiveById(Long id);

    Optional<Camera> findByRtspUrl(String rtspUrl);
}
