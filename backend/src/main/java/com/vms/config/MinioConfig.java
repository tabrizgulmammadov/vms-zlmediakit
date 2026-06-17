package com.vms.config;

import io.minio.BucketExistsArgs;
import io.minio.MakeBucketArgs;
import io.minio.MinioClient;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class MinioConfig {

    @Bean
    public MinioClient minioClient(VmsProperties props) throws Exception {
        MinioClient client = MinioClient.builder()
                .endpoint(props.minio().endpoint())
                .credentials(props.minio().accessKey(), props.minio().secretKey())
                .build();
        String bucket = props.minio().bucket();
        if (!client.bucketExists(BucketExistsArgs.builder().bucket(bucket).build())) {
            client.makeBucket(MakeBucketArgs.builder().bucket(bucket).build());
        }
        return client;
    }
}
