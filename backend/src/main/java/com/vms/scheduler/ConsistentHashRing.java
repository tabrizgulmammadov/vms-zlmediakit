package com.vms.scheduler;

import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * Consistent hash ring with virtual nodes.
 *
 * WHY consistent hashing (not modulo):
 *   When an origin pod joins or leaves, only ~1/N of cameras are reassigned
 *   rather than all of them — preventing an RTSP reconnect storm that would
 *   saturate surviving pods with simultaneous reconnects.
 *
 * PRODUCTION VALIDITY:
 *   ✓ Immutable after construction — no lock needed for concurrent ownerOf() reads
 *   ✓ FNV-1a hash: O(key-length), excellent avalanche, no cryptographic overhead
 *     (MD5 was the previous choice — correct distribution but ~10x slower)
 *   ✓ 160 virtual nodes/pod → standard deviation of load ≈ 1/√160 ≈ 7.9% — acceptable
 *     for uniform-spec StatefulSet pods; increase to 300 if pods vary significantly
 *   ✓ O(log V) ownerOf() via TreeMap.ceilingEntry (V = total vnodes)
 *   ✓ Rebuilt only when node membership changes (rare for StatefulSets)
 *
 * KNOWN LIMITATIONS:
 *   - No weighted nodes: assumes all pods have equal capacity. If you run mixed
 *     pod sizes, assign more vnodes to larger pods proportionally.
 *   - The ring lives in-memory in the scheduler process. ShedLock (Redis) ensures
 *     only one replica holds the live ring and drives assignments. The losing replica
 *     serves HTTP without a live ring — that's intentional.
 *   - For 1000+ nodes, consider Jump Consistent Hash (O(1) space, perfect balance)
 *     at the cost of not supporting arbitrary node removal.
 */
public final class ConsistentHashRing {

    private static final int VNODES_PER_NODE = 160;

    private final TreeMap<Long, String> ring = new TreeMap<>();
    private final Set<String> members;

    public ConsistentHashRing(Collection<String> nodeIds) {
        this.members = Set.copyOf(nodeIds);
        for (String node : nodeIds) {
            for (int v = 0; v < VNODES_PER_NODE; v++) {
                ring.put(fnv1a64(node + "#" + v), node);
            }
        }
    }

    /** Owning node for a camera id; empty if no nodes are alive. */
    public Optional<String> ownerOf(long cameraId) {
        if (ring.isEmpty()) return Optional.empty();
        long h = fnv1a64("cam:" + cameraId);
        Map.Entry<Long, String> e = ring.ceilingEntry(h);
        return Optional.of(e != null ? e.getValue() : ring.firstEntry().getValue());
    }

    public Set<String> members() { return members; }

    /**
     * FNV-1a 64-bit hash. Chosen over MD5 for consistent hashing because:
     *   - Non-cryptographic: ~10x faster than MD5
     *   - Excellent avalanche and uniform distribution across the ring
     *   - No external dependencies, no checked exceptions
     */
    private static long fnv1a64(String key) {
        long h = 0xcbf29ce484222325L;
        for (byte b : key.getBytes(StandardCharsets.UTF_8)) {
            h ^= (b & 0xFF);
            h *= 0x100000001b3L;
        }
        return h;
    }
}
