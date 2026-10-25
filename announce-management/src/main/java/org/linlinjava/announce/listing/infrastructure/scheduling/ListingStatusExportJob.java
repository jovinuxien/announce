package org.linlinjava.announce.listing.infrastructure.scheduling;

import org.linlinjava.announce.listing.application.ListingStatusExportService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Writes the recheck url lists for the status spiders every {@code announce.listing.status.cron} (default every six
 * hours, just before the {@code announce-recheck.timer} runs them). Disable with {@code announce.listing.status.enabled=false}.
 */
@Component
@EnableScheduling
@ConditionalOnProperty(prefix = "announce.listing.status", name = "enabled", havingValue = "true", matchIfMissing = true)
public class ListingStatusExportJob {

    private static final Logger log = LoggerFactory.getLogger(ListingStatusExportJob.class);

    private final ListingStatusExportService export;

    public ListingStatusExportJob(ListingStatusExportService export) {
        this.export = export;
    }

    @Scheduled(cron = "${announce.listing.status.cron:0 0 */6 * * *}")
    public void exportRecheckLists() {
        export.export().subscribe(m -> { }, e -> log.error("crawled listing status export failed", e));
    }
}
