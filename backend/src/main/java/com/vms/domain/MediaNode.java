package com.vms.domain;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;

import java.time.OffsetDateTime;

@Entity
@Table(name = "media_nodes")
@Getter @Setter
public class MediaNode {

    @Id
    private String id;            // pod name, stable for StatefulSet

    @Column(nullable = false)
    private String host;          // pod DNS (zlm-origin-0.zlm-origin-headless...)

    @Column(name = "api_port", nullable = false)
    private int apiPort;

    private boolean alive = true;

    @Column(name = "last_keepalive", nullable = false)
    private OffsetDateTime lastKeepalive = OffsetDateTime.now();

    @Column(name = "created_at", updatable = false)
    private OffsetDateTime createdAt = OffsetDateTime.now();
    @Column(name = "updated_at")
    private OffsetDateTime updatedAt = OffsetDateTime.now();
    @Column(name = "deleted_at")
    private OffsetDateTime deletedAt;
}
