package com.vms.media;

import com.fasterxml.jackson.databind.JsonNode;
import com.vms.config.VmsProperties;
import com.vms.domain.MediaNode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * Thin client over ZLMediaKit's HTTP API. All calls are idempotent from the
 * scheduler's point of view.
 *
 * Key API used:
 *  - addStreamProxy : pull an RTSP source into ZLM (auto-reconnect built in)
 *  - delStreamProxy : stop pulling
 *  - webrtc         : WHEP-style play; POST SDP offer, receive answer
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class ZlmClient {

    private final RestClient http;
    private final VmsProperties props;

    public void addStreamProxy(MediaNode node, String streamId, String rtspUrl, boolean record) {
        String url = UriComponentsBuilder
                .fromHttpUrl(base(node) + "/index/api/addStreamProxy")
                .queryParam("secret", props.zlm().secret())
                .queryParam("vhost", "__defaultVhost__")
                .queryParam("app", "live")
                .queryParam("stream", streamId)
                .queryParam("url", rtspUrl)
                .queryParam("rtp_type", "0")            // RTSP over TCP: survives the internet far better than UDP
                .queryParam("enable_rtsp", "1")
                .queryParam("enable_rtmp", "1")
                .queryParam("enable_hls", "0")
                .queryParam("enable_fmp4", "1")          // for HTTP-fMP4 grid playback
                .queryParam("enable_mp4", record ? "1" : "0")   // segmented MP4 DVR
                .queryParam("mp4_max_second", String.valueOf(props.recording().chunkSeconds()))
                .queryParam("auto_close", "0")           // VMS ingest must NOT stop when nobody watches
                .toUriString();
        JsonNode resp = http.get().uri(url).retrieve().body(JsonNode.class);
        check(resp, "addStreamProxy " + streamId + " on " + node.getId());
    }

    public void delStreamProxy(MediaNode node, String streamId) {
        // proxy key format used by ZLM: vhost/app/stream
        String key = "__defaultVhost__/live/" + streamId;
        String url = UriComponentsBuilder
                .fromHttpUrl(base(node) + "/index/api/delStreamProxy")
                .queryParam("secret", props.zlm().secret())
                .queryParam("key", key)
                .toUriString();
        try {
            http.get().uri(url).retrieve().body(JsonNode.class);
        } catch (Exception e) {
            log.debug("delStreamProxy {} on {} (ignored): {}", streamId, node.getId(), e.getMessage());
        }
    }

    /** WHEP signaling: forward the browser's SDP offer, return ZLM's SDP answer.
     *  playToken is appended as ?token= so the on_play hook can validate it. */
    public String webrtcPlay(MediaNode node, String streamId, String playToken, String offerSdp) {
        String url = UriComponentsBuilder
                .fromHttpUrl(base(node) + "/index/api/webrtc")
                .queryParam("secret", props.zlm().secret())
                .queryParam("app", "live")
                .queryParam("stream", streamId)
                .queryParam("type", "play")
                .queryParam("token", playToken)
                .toUriString();
        JsonNode resp = http.post().uri(url)
                .contentType(MediaType.TEXT_PLAIN)
                .body(offerSdp)
                .retrieve().body(JsonNode.class);
        check(resp, "webrtc play " + streamId);
        return resp.get("sdp").asText();
    }

    private String base(MediaNode node) {
        return "http://" + node.getHost() + ":" + node.getApiPort();
    }

    private void check(JsonNode resp, String op) {
        if (resp == null || resp.path("code").asInt(-1) != 0) {
            throw new IllegalStateException("ZLM " + op + " failed: " + resp);
        }
    }
}
