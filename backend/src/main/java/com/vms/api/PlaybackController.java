package com.vms.api;

import com.vms.domain.Camera;
import com.vms.domain.MediaNode;
import com.vms.media.ZlmClient;
import com.vms.repo.CameraRepository;
import com.vms.repo.MediaNodeRepository;
import com.vms.security.JwtService;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;

/**
 * Live playback: WebRTC signaling (WHEP-style) + HTTP-fMP4 URLs.
 *
 * Play token flow:
 *   1. Browser authenticates → holds an API JWT (sub = userId, role = X)
 *   2. Browser calls GET /api/play/token/{cameraId} → gets a 5-minute play token
 *   3. Browser passes play token to ZLM stream URL as ?token=<play-token>
 *   4. ZLM calls on_play hook → backend validates the play token and camera access
 *   5. ZLM allows or denies the stream based on on_play response
 */
@RestController
@RequestMapping("/api/play")
@Profile("!uploader")
@RequiredArgsConstructor
public class PlaybackController {

    private final CameraRepository cameras;
    private final MediaNodeRepository nodes;
    private final ZlmClient zlm;
    private final JwtService jwtService;

    /**
     * Issues a short-lived play token for a camera. The token is scoped to a single
     * cameraId and expires in 5 minutes, limiting the blast radius of a leaked token.
     *
     * Requires: valid API JWT in Authorization header.
     */
    @GetMapping("/token/{cameraId}")
    public Map<String, Object> getPlayToken(@PathVariable Long cameraId,
                                            Authentication auth) {
        cameras.findActiveById(cameraId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "camera not found"));
        String token = jwtService.generatePlayToken(auth.getName(), cameraId);
        return Map.of(
                "token", token,
                "cameraId", cameraId,
                "expiresInSeconds", 300
        );
    }

    /** WebRTC signaling (WHEP). Requires: valid API JWT. */
    @PostMapping(value = "/webrtc/{cameraId}", consumes = MediaType.ALL_VALUE, produces = "application/sdp")
    public String whep(@PathVariable Long cameraId,
                       @RequestParam(defaultValue = "main") String profile,
                       @RequestBody String offerSdp,
                       Authentication auth) {
        Camera cam = cameras.findActiveById(cameraId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "camera not found"));
        if (cam.getAssignedNode() == null) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "camera not yet assigned");
        }
        MediaNode node = nodes.findById(cam.getAssignedNode())
                .filter(MediaNode::isAlive)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "media node unavailable"));
        String streamId = "sub".equals(profile) && cam.getRtspSubstreamUrl() != null
                ? cam.subStreamId() : cam.streamId();
        String playToken = jwtService.generatePlayToken(auth.getName(), cameraId);
        return zlm.webrtcPlay(node, streamId, playToken, offerSdp);
    }

    /** HTTP-fMP4 URL for the grid view (passive monitoring, 2-3s latency). */
    @GetMapping("/fmp4/{cameraId}")
    public Map<String, String> fmp4Url(@PathVariable Long cameraId) {
        Camera cam = cameras.findActiveById(cameraId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "camera not found"));
        MediaNode node = nodes.findById(cam.getAssignedNode())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "unassigned"));
        String stream = cam.getRtspSubstreamUrl() != null ? cam.subStreamId() : cam.streamId();
        return Map.of("url", "http://" + node.getHost() + ":" + node.getApiPort()
                + "/live/" + stream + ".live.mp4");
    }
}
