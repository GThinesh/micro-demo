package com.microdemo.search.rebuild;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Fresh deployments start in rebuild state IDLE while Catalog already holds
 * seeded books that have no events. Until the first rebuild completes (or
 * after a failed attempt), bootstrap a full rebuild from Catalog. Restarts of
 * an already-completed deployment leave the persisted index alone.
 */
@Component
public class IndexBootstrap {

    private static final Logger log = LoggerFactory.getLogger(IndexBootstrap.class);

    private final RebuildService rebuildService;
    private final boolean enabled;

    public IndexBootstrap(RebuildService rebuildService,
                          @Value("${search.rebuild.bootstrap-enabled:true}") boolean enabled) {
        this.rebuildService = rebuildService;
        this.enabled = enabled;
    }

    @Scheduled(fixedDelayString = "${search.rebuild.bootstrap-interval-ms:5000}",
            initialDelayString = "${search.rebuild.bootstrap-interval-ms:5000}")
    public void bootstrapIfNeeded() {
        if (!enabled) {
            return;
        }
        try {
            RebuildStatus status = rebuildService.status();
            if ("RUNNING".equals(status.state()) || "COMPLETED".equals(status.state())) {
                return;
            }
            log.info("Search rebuild state is {}; starting bootstrap reindex from Catalog", status.state());
            rebuildService.startRebuild();
        } catch (RuntimeException error) {
            log.debug("Search bootstrap skipped: {}", error.getMessage());
        }
    }
}
