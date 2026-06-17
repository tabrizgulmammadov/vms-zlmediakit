package com.vms.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.vms.config.VmsProperties;
import com.vms.domain.Camera;
import com.vms.kafka.Events;
import com.vms.repo.CameraRepository;
import com.vms.scheduler.NodeRegistry;
import com.vms.security.JwtService;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;
import java.util.Optional;

/**
 * ZLMediaKit webhook receiver.
 *
 * Security: hook URLs include ?hookSecret=<ZLM_SECRET>; every handler calls
 * validateHookSecret() first. NetworkPolicy further restricts callers to
 * pods in the vms namespace (defence in depth).
 */
@RestController
@RequestMapping("/api/zlm/hooks")
@Profile("!uploader")
@RequiredArgsConstructor
@Slf4j
public class ZlmHookController {

    private static final Map<String, Object> OK   = Map.of("code", 0, "msg", "ok");
    private static final Map<String, Object> DENY = Map.of("code", -1, "msg", "unauthorized");

    private final NodeRegistry registry;
    private final CameraRepository cameras;
    private final KafkaTemplate<String, Object> kafka;
    private final VmsProperties props;
    private final JwtService jwtService;

    @PostMapping("/on_server_started")
    public Map<String, Object> onServerStarted(@RequestParam String hookSecret,
                                               @RequestBody JsonNode body) {
        validateHookSecret(hookSecret);
        String nodeId = body.path("general.mediaServerId").asText(body.path("mediaServerId").asText(""));
        if (!nodeId.isBlank()) registry.register(nodeId);
        return OK;
    }

    @PostMapping("/on_server_keepalive")
    public Map<String, Object> onKeepalive(@RequestParam String hookSecret,
                                           @RequestBody JsonNode body) {
        validateHookSecret(hookSecret);
        String nodeId = body.path("mediaServerId").asText("");
        if (!nodeId.isBlank()) registry.keepalive(nodeId);
        return OK;
    }

    @PostMapping("/on_publish")
    public Map<String, Object> onPublish(@RequestParam String hookSecret,
                                         @RequestBody JsonNode body) {
        validateHookSecret(hookSecret);
        String app = body.path("app").asText();
        String stream = body.path("stream").asText();
        if (!"live".equals(app) || !stream.startsWith("cam")) {
            return Map.of("code", -1, "msg", "publish rejected");
        }
        return Map.of("code", 0, "msg", "ok", "enable_mp4", false);
    }

    /**
     * ZLM calls this before allowing a viewer to play a stream.
     *
     * Expected flow:
     *   1. Viewer calls GET /api/play/token/{cameraId} → receives a play token (5 min TTL)
     *   2. Viewer appends ?token=<play-token> to the ZLM stream URL
     *   3. ZLM sends on_play with body.params = "token=<play-token>"
     *   4. We validate the play token: correct signature, not expired, cameraId matches stream
     *
     * Returns {"code":0} to allow or {"code":-1} to deny.
     * ZLM will reject the viewer connection on any non-zero code.
     */
    @PostMapping("/on_play")
    public Map<String, Object> onPlay(@RequestParam String hookSecret,
                                      @RequestBody JsonNode body) {
        validateHookSecret(hookSecret);

        String stream  = body.path("stream").asText("");
        String params  = body.path("params").asText("");  // raw query string: "token=eyJ..."

        String playToken = extractQueryParam(params, "token");
        if (playToken == null) {
            log.warn("on_play denied: missing token for stream={}", stream);
            return DENY;
        }

        Claims claims;
        try {
            claims = jwtService.validate(playToken);
        } catch (JwtException e) {
            log.warn("on_play denied: invalid/expired play token for stream={}: {}", stream, e.getMessage());
            return DENY;
        }

        if (!jwtService.isPlayToken(claims)) {
            log.warn("on_play denied: token type is not 'play' for stream={}", stream);
            return DENY;
        }

        Long tokenCameraId = jwtService.getClaimedCameraId(claims);
        Optional<Long> streamCameraId = parseCameraId(stream);

        if (tokenCameraId == null || streamCameraId.isEmpty() || !tokenCameraId.equals(streamCameraId.get())) {
            log.warn("on_play denied: token cameraId={} does not match stream={}", tokenCameraId, stream);
            return DENY;
        }

        log.debug("on_play allowed: user={} cam={}", claims.getSubject(), tokenCameraId);
        return OK;
    }

    @PostMapping("/on_stream_changed")
    public Map<String, Object> onStreamChanged(@RequestParam String hookSecret,
                                               @RequestBody JsonNode body) {
        validateHookSecret(hookSecret);
        String stream  = body.path("stream").asText("");
        boolean regist = body.path("regist").asBoolean(false);
        String nodeId  = body.path("mediaServerId").asText("");
        String schema  = body.path("schema").asText("");
        if (!"rtsp".equals(schema) || !stream.startsWith("cam") || stream.endsWith("_sub")) return OK;

        parseCameraId(stream).flatMap(cameras::findActiveById).ifPresent(cam -> {
            cam.setStreamState(regist ? Camera.StreamState.PUBLISHING : Camera.StreamState.ASSIGNED);
            cameras.save(cam);
            kafka.send(props.topics().cameraEvents(), String.valueOf(cam.getId()),
                    new Events.CameraEvent(cam.getId(), regist ? "STREAM_UP" : "STREAM_DOWN", nodeId,
                            System.currentTimeMillis()));
        });
        return OK;
    }

    /**
     * All streams — both origin ingest and edge relay — must stay open permanently.
     * Origin streams are DVR-recorded continuously (auto_close=0 on addStreamProxy).
     * Edge relay streams are kept live so the first viewer gets immediate playback
     * without waiting for a ZLM pull to establish.
     */
    @PostMapping("/on_stream_none_reader")
    public Map<String, Object> onNoneReader(@RequestParam String hookSecret,
                                            @RequestBody JsonNode body) {
        validateHookSecret(hookSecret);
        return Map.of("code", 0, "close", false);
    }

    @PostMapping("/on_record_mp4")
    public Map<String, Object> onRecordMp4(@RequestParam String hookSecret,
                                           @RequestBody JsonNode body) {
        validateHookSecret(hookSecret);
        String stream = body.path("stream").asText("");
        parseCameraId(stream).ifPresent(camId -> {
            Events.ChunkRecorded ev = new Events.ChunkRecorded(
                    camId,
                    body.path("mediaServerId").asText(""),
                    body.path("file_path").asText(""),
                    body.path("start_time").asLong(),
                    (long) (body.path("time_len").asDouble() * 1000),
                    body.path("file_size").asLong());
            kafka.send(props.topics().chunkRecorded(), ev.nodeId(), ev);
        });
        return OK;
    }

    // -------------------------------------------------------------------------

    private void validateHookSecret(String provided) {
        if (!props.zlm().secret().equals(provided)) {
            log.warn("hook rejected: invalid hookSecret");
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "invalid hook secret");
        }
    }

    /** Parses a single named parameter from a raw query string (key=value&key2=value2). */
    private static String extractQueryParam(String queryString, String name) {
        if (queryString == null || queryString.isBlank()) return null;
        String prefix = name + "=";
        for (String part : queryString.split("&")) {
            if (part.startsWith(prefix)) {
                String value = part.substring(prefix.length());
                return value.isBlank() ? null : value;
            }
        }
        return null;
    }

    private static Optional<Long> parseCameraId(String stream) {
        try {
            String s = stream.startsWith("cam") ? stream.substring(3) : stream;
            if (s.endsWith("_sub")) s = s.substring(0, s.length() - 4);
            return Optional.of(Long.parseLong(s));
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
    }
}
