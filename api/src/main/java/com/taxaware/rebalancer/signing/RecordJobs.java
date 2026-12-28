package com.taxaware.rebalancer.signing;

import java.time.Duration;
import java.time.Instant;
import net.javacrumbs.shedlock.core.LockConfiguration;
import net.javacrumbs.shedlock.core.LockingTaskExecutor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Background work for signed records: sign PENDING records once signing is back (every instance,
 * rows are claimed with SKIP LOCKED), and each night checkpoint the audit chain and run the full
 * integrity check (one instance, under a ShedLock lock).
 */
@Component
public class RecordJobs {

    private static final Logger log = LoggerFactory.getLogger(RecordJobs.class);

    private final SignedRecordService records;
    private final LockingTaskExecutor locks;

    public RecordJobs(SignedRecordService records, LockingTaskExecutor locks) {
        this.records = records;
        this.locks = locks;
    }

    @Scheduled(fixedDelayString = "${rebalancer.signing.retry-interval:60s}",
            initialDelayString = "${rebalancer.signing.retry-interval:60s}")
    public void retryPending() {
        try {
            records.retryPending();
        } catch (RuntimeException e) {
            log.warn("Could not retry pending records", e);
        }
    }

    @Scheduled(cron = "${rebalancer.signing.nightly-cron:0 15 2 * * *}", zone = "UTC")
    public void nightly() {
        locks.executeWithLock((Runnable) () -> {
            try {
                records.checkpointAudit();
            } catch (RuntimeException e) {
                log.warn("Audit checkpoint skipped: {}", e.getMessage());
            }
            records.integrity();
        }, new LockConfiguration(Instant.now(), "signed-records-nightly", Duration.ofMinutes(30), Duration.ofSeconds(5)));
    }
}
