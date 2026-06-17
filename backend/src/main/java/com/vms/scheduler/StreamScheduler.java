package com.vms.scheduler;

import com.vms.domain.Camera;
import com.vms.domain.MediaNode;
import com.vms.media.ZlmClient;
import com.vms.repo.CameraRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Control plane: declarative reconcile loop (Kubernetes-style).
 *
 *   desired = enabled cameras, each owned by ring.ownerOf(cameraId)
 *   actual  = camera.assignedNode + ZLM proxy presence
 *
 * @SchedulerLock ensures exactly one replica runs reconcile() at a time.
 * The losing replica skips the cycle but keeps serving HTTP. If the lock
 * holder crashes, the lock expires after lockAtMostFor (25s) and another
 * replica takes over — with no more than one missed cycle.
 *
 * Bounded by MAX_MOVES_PER_CYCLE to prevent RTSP reconnect storms when a
 * node dies: cameras are reassigned gradually over multiple cycles.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class StreamScheduler {

    private static final int MAX_MOVES_PER_CYCLE = 200;

    private final CameraRepository cameras;
    private final NodeRegistry registry;
    private final ZlmClient zlm;

    private volatile ConsistentHashRing ring = new ConsistentHashRing(List.of());

    @Scheduled(fixedDelayString = "10000", initialDelay = 5000)
    @SchedulerLock(name = "StreamScheduler_reconcile", lockAtMostFor = "PT25S", lockAtLeastFor = "PT5S")
    public void reconcile() {
        List<MediaNode> alive = registry.reapAndGetAlive();
        Set<String> aliveIds = alive.stream().map(MediaNode::getId).collect(Collectors.toSet());
        Map<String, MediaNode> byId = alive.stream().collect(Collectors.toMap(MediaNode::getId, Function.identity()));

        if (!aliveIds.equals(ring.members())) {
            log.info("ring rebuild: {} -> {}", ring.members(), aliveIds);
            ring = new ConsistentHashRing(aliveIds);
        }
        if (aliveIds.isEmpty()) {
            log.warn("no alive media nodes; skipping reconcile");
            return;
        }

        int moves = 0;
        Set<Long> moved = new HashSet<>();
        for (Camera cam : cameras.findAllEnabled()) {
            if (moves >= MAX_MOVES_PER_CYCLE) break;

            String owner = ring.ownerOf(cam.getId()).orElse(null);
            if (owner == null) continue;

            boolean wrongNode = !owner.equals(cam.getAssignedNode());
            boolean needsStart = cam.getStreamState() == Camera.StreamState.OFFLINE
                              || cam.getStreamState() == Camera.StreamState.ERROR;
            if (!wrongNode && !needsStart) continue;

            try {
                if (wrongNode && cam.getAssignedNode() != null && byId.containsKey(cam.getAssignedNode())) {
                    zlm.delStreamProxy(byId.get(cam.getAssignedNode()), cam.streamId());
                    if (cam.getRtspSubstreamUrl() != null) {
                        zlm.delStreamProxy(byId.get(cam.getAssignedNode()), cam.subStreamId());
                    }
                }
                MediaNode target = byId.get(owner);
                zlm.addStreamProxy(target, cam.streamId(), cam.getRtspUrl(), cam.isRecording());
                if (cam.getRtspSubstreamUrl() != null) {
                    zlm.addStreamProxy(target, cam.subStreamId(), cam.getRtspSubstreamUrl(), false);
                }
                cam.setAssignedNode(owner);
                cam.setStreamState(Camera.StreamState.ASSIGNED);
                cam.setLastError(null);
                cameras.save(cam);
                moves++;
                moved.add(cam.getId());
            } catch (Exception e) {
                cam.setStreamState(Camera.StreamState.ERROR);
                cam.setLastError(abbreviate(e.getMessage()));
                cameras.save(cam);
                log.warn("assign failed cam={} node={}: {}", cam.getId(), owner, e.getMessage());
            }
        }
        if (moves > 0) log.info("reconcile: {} cameras (re)assigned: {}", moves,
                moved.size() <= 20 ? moved : moved.size() + " ids");
    }

    public ConsistentHashRing ring() { return ring; }

    private static String abbreviate(String s) {
        return s == null ? null : s.length() > 500 ? s.substring(0, 500) : s;
    }
}
