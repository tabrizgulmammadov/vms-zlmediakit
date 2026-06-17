package com.vms.api;

import com.vms.domain.Camera;
import com.vms.repo.CameraRepository;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.time.OffsetDateTime;
import java.util.List;

@RestController
@RequestMapping("/api/cameras")
@Profile("!uploader")
@RequiredArgsConstructor
public class CameraController {

    private final CameraRepository repo;

    public record CameraRequest(
            @NotBlank String name,
            @NotBlank String rtspUrl,
            String rtspSubstreamUrl,
            Boolean enabled,
            Boolean recording,
            String region) {}

    @GetMapping
    public List<Camera> list() {
        return repo.findAllActive();
    }

    @GetMapping("/{id}")
    public Camera get(@PathVariable Long id) {
        return repo.findActiveById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "camera not found"));
    }

    @PostMapping
    public ResponseEntity<Camera> create(@Valid @RequestBody CameraRequest req) {
        repo.findByRtspUrl(req.rtspUrl()).ifPresent(c -> {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "rtsp_url already registered");
        });
        Camera cam = new Camera();
        apply(cam, req);
        // scheduler picks it up on the next reconcile cycle (<=10s)
        return ResponseEntity.status(HttpStatus.CREATED).body(repo.save(cam));
    }

    @PutMapping("/{id}")
    public Camera update(@PathVariable Long id, @Valid @RequestBody CameraRequest req) {
        Camera cam = get(id);
        boolean urlChanged = !cam.getRtspUrl().equals(req.rtspUrl());
        apply(cam, req);
        if (urlChanged) cam.setStreamState(Camera.StreamState.OFFLINE); // forces re-proxy
        return repo.save(cam);
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable Long id) {
        Camera cam = get(id);
        cam.setDeletedAt(OffsetDateTime.now());
        cam.setEnabled(false);
        repo.save(cam);
        return ResponseEntity.noContent().build();
    }

    private static void apply(Camera cam, CameraRequest req) {
        cam.setName(req.name());
        cam.setRtspUrl(req.rtspUrl());
        cam.setRtspSubstreamUrl(req.rtspSubstreamUrl());
        if (req.enabled() != null) cam.setEnabled(req.enabled());
        if (req.recording() != null) cam.setRecording(req.recording());
        if (req.region() != null) cam.setRegion(req.region());
    }
}
