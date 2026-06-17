package com.vms.config;

import com.vms.config.VmsProperties;
import com.vms.security.JwtAuthFilter;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import java.util.List;

/**
 * Security rules:
 *
 *  OPEN (no token required):
 *    /api/zlm/hooks/**     — cluster-internal only (NetworkPolicy + hookSecret param)
 *    /actuator/health/**   — k8s liveness/readiness probes
 *    /actuator/prometheus  — scraped by Prometheus in-cluster
 *
 *  AUTHENTICATED (valid JWT Bearer token required):
 *    /api/cameras/**       — CRUD; ADMIN/OPERATOR only for write ops
 *    /api/play/**          — live stream signaling; any authenticated role
 *    /api/archive/**       — archive access; any authenticated role
 *
 * Role-level access control (read/write split) is enforced via @PreAuthorize
 * on individual controller methods when needed.
 */
@Configuration
@EnableWebSecurity
@EnableMethodSecurity
@Profile("!uploader")
@RequiredArgsConstructor
public class SecurityConfig {

    private final JwtAuthFilter jwtAuthFilter;
    private final VmsProperties props;

    @Bean
    public SecurityFilterChain filterChain(HttpSecurity http) throws Exception {
        http
            .cors(c -> c.configurationSource(corsSource()))
            .csrf(AbstractHttpConfigurer::disable)
            .sessionManagement(sm -> sm.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .authorizeHttpRequests(auth -> auth
                // ZLM hooks — protected by hookSecret param + NetworkPolicy
                .requestMatchers("/api/zlm/hooks/**").permitAll()
                // k8s probes and Prometheus scrape
                .requestMatchers("/actuator/health/**", "/actuator/prometheus").permitAll()
                // Everything else requires a valid JWT
                .anyRequest().authenticated()
            )
            .addFilterBefore(jwtAuthFilter, UsernamePasswordAuthenticationFilter.class);

        return http.build();
    }

    @Bean
    public CorsConfigurationSource corsSource() {
        List<String> origins = props.security().corsAllowedOrigins();
        CorsConfiguration cfg = new CorsConfiguration();
        if (origins != null && origins.size() == 1 && "*".equals(origins.get(0))) {
            cfg.addAllowedOriginPattern("*");
        } else if (origins != null) {
            origins.forEach(cfg::addAllowedOrigin);
        }
        cfg.setAllowedMethods(List.of("GET", "POST", "PUT", "DELETE", "OPTIONS"));
        cfg.setAllowedHeaders(List.of("*"));
        cfg.setAllowCredentials(origins == null || !origins.contains("*"));
        cfg.setMaxAge(3600L);
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", cfg);
        return source;
    }
}
