package com.vms.domain;

import jakarta.persistence.*;
import lombok.Data;
import lombok.Getter;
import lombok.Setter;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

import java.time.OffsetDateTime;

@Entity
@Table(name = "cameras")
@Getter @Setter
public class Camera {

    public enum StreamState { OFFLINE, ASSIGNED, PUBLISHING, ERROR }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private String name;

    @Column(name = "rtsp_url", nullable = false, unique = true)
    private String rtspUrl;

    @Column(name = "rtsp_substream_url")
    private String rtspSubstreamUrl;

    private boolean enabled = true;
    private boolean recording = true;
    private String region = "default";

    @Column(name = "assigned_node")
    private String assignedNode;

    @Enumerated(EnumType.STRING)
    @Column(name = "stream_state", nullable = false)
    private StreamState streamState = StreamState.OFFLINE;

    @Column(name = "last_error")
    private String lastError;

    @CreationTimestamp @Column(name = "created_at", updatable = false)
    private OffsetDateTime createdAt;
    @UpdateTimestamp @Column(name = "updated_at")
    private OffsetDateTime updatedAt;
    @Column(name = "deleted_at")
    private OffsetDateTime deletedAt;

    /** ZLM stream id for the main stream, e.g. cam42 */
    @Transient
    public String streamId() { return "cam" + id; }
    @Transient
    public String subStreamId() { return "cam" + id + "_sub"; }
}
