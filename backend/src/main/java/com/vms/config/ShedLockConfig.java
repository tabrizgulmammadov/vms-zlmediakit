package com.vms.config;

import net.javacrumbs.shedlock.provider.redis.spring.RedisLockProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.data.redis.connection.RedisConnectionFactory;

/**
 * ShedLock uses Redis as the lock store. The StreamScheduler reconcile()
 * method is annotated with @SchedulerLock — only one replica acquires the
 * lock and runs the body; others skip that cycle and remain available for HTTP.
 */
@Configuration
@Profile("!uploader")
public class ShedLockConfig {

    @Bean
    public RedisLockProvider lockProvider(RedisConnectionFactory connectionFactory) {
        return new RedisLockProvider(connectionFactory, "vms");
    }
}
