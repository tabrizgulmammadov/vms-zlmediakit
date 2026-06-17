package com.vms.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "vms")
public record VmsProperties(Zlm zlm, Recording recording, Minio minio, Topics topics, Security security) {
    public record Zlm(String secret, int apiPort, String originHeadless, int nodeStaleSeconds) {}
    public record Recording(int chunkSeconds) {}
    public record Minio(String endpoint, String accessKey, String secretKey, String bucket, int presignMinutes) {}
    public record Topics(String chunkRecorded, String chunkStored, String cameraEvents) {}
    public record Security(String jwtSecret, java.util.List<String> corsAllowedOrigins) {}
}
