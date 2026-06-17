package com.vms.repo;

import com.vms.domain.MediaNode;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface MediaNodeRepository extends JpaRepository<MediaNode, String> {
    List<MediaNode> findByAliveTrueAndDeletedAtIsNull();
}
