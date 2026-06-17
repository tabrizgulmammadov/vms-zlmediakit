package com.vms.scheduler;

import com.vms.config.VmsProperties;
import com.vms.domain.MediaNode;
import com.vms.repo.MediaNodeRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.util.List;

/**
 * Tracks ZLM origin pods. Pods self-register through the on_server_started hook
 * and prove liveness through on_server_keepalive (every 10s by ZLM default).
 * A node missing keepalives for vms.zlm.node-stale-seconds is marked dead,
 * which triggers reassignment of its cameras by the StreamScheduler.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class NodeRegistry {

    private final MediaNodeRepository repo;
    private final VmsProperties props;

    @Transactional
    public void register(String nodeId) {
        MediaNode node = repo.findById(nodeId).orElseGet(MediaNode::new);
        node.setId(nodeId);
        // StatefulSet pods have stable DNS: {pod}.{headlessService}
        node.setHost(nodeId + "." + props.zlm().originHeadless());
        node.setApiPort(props.zlm().apiPort());
        node.setAlive(true);
        node.setLastKeepalive(OffsetDateTime.now());
        node.setUpdatedAt(OffsetDateTime.now());
        node.setDeletedAt(null);
        repo.save(node);
        log.info("media node registered/refreshed: {}", nodeId);
    }

    @Transactional
    public void keepalive(String nodeId) {
        repo.findById(nodeId).ifPresentOrElse(n -> {
            n.setAlive(true);
            n.setLastKeepalive(OffsetDateTime.now());
            repo.save(n);
        }, () -> register(nodeId));
    }

    /** Mark stale nodes dead. Returns the currently alive set. */
    @Transactional
    public List<MediaNode> reapAndGetAlive() {
        OffsetDateTime cutoff = OffsetDateTime.now().minusSeconds(props.zlm().nodeStaleSeconds());
        List<MediaNode> all = repo.findByAliveTrueAndDeletedAtIsNull();
        for (MediaNode n : all) {
            if (n.getLastKeepalive().isBefore(cutoff)) {
                n.setAlive(false);
                repo.save(n);
                log.warn("media node {} marked DEAD (no keepalive since {})", n.getId(), n.getLastKeepalive());
            }
        }
        return repo.findByAliveTrueAndDeletedAtIsNull();
    }
}
