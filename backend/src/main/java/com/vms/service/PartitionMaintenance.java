package com.vms.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;

/**
 * Keeps daily partitions of camera_records rolling forward, and detaches
 * partitions older than the hot-retention window for cold archival.
 *
 * Note on the dynamic SQL: PostgreSQL DDL (CREATE TABLE, ALTER TABLE DETACH
 * PARTITION) cannot use parameterized values for identifiers. The table suffix
 * is derived exclusively from LocalDate.now(), which always produces a
 * fixed-format YYYYMMDD string — no injection vector exists.
 */
@Service
@Profile("!uploader")
@RequiredArgsConstructor
@Slf4j
public class PartitionMaintenance {

    private static final int HOT_RETENTION_DAYS = 31;
    private static final DateTimeFormatter SUFFIX_FMT = DateTimeFormatter.BASIC_ISO_DATE; // YYYYMMDD

    private final JdbcTemplate jdbc;

    @Scheduled(cron = "0 30 0 * * *")
    public void roll() {
        LocalDate today = LocalDate.now();
        for (int i = 0; i <= 7; i++) {
            LocalDate day = today.plusDays(i);
            String suffix = day.format(SUFFIX_FMT);
            String nextSuffix = day.plusDays(1).format(SUFFIX_FMT);
            jdbc.execute(
                "CREATE TABLE IF NOT EXISTS camera_records_" + suffix +
                " PARTITION OF camera_records" +
                " FOR VALUES FROM ('" + day + "') TO ('" + day.plusDays(1) + "')"
            );
            log.debug("ensured partition camera_records_{}", suffix);
        }

        LocalDate coldDay = today.minusDays(HOT_RETENTION_DAYS);
        String coldSuffix = coldDay.format(SUFFIX_FMT);
        try {
            jdbc.execute("ALTER TABLE camera_records DETACH PARTITION camera_records_" + coldSuffix + " CONCURRENTLY");
            log.info("detached cold partition camera_records_{}", coldSuffix);
        } catch (Exception e) {
            // CONCURRENTLY detach may fail if partition doesn't exist yet or is already detached — both are safe to ignore
            log.debug("detach camera_records_{} skipped: {}", coldSuffix, e.getMessage());
        }
    }
}
