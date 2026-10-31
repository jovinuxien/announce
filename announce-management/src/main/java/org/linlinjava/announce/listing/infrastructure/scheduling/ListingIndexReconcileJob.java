package org.linlinjava.announce.listing.infrastructure.scheduling;

import org.linlinjava.announce.listing.application.ListingIndexReconcileService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Keeps the table and the search index in step: every {@code announce.listing.reconcile.cron} (default five minutes)
 * the PENDING_* rows are retried; once a day ({@code announce.listing.reconcile.daily-cron}) the documents of rows that
 * may not be shown but are still recorded INDEXED are removed. Disable with {@code announce.listing.reconcile.enabled=false}.
 */
@Component
@EnableScheduling
@ConditionalOnProperty(prefix = "announce.listing.reconcile", name = "enabled", havingValue = "true", matchIfMissing = true)
public class ListingIndexReconcileJob {

    private static final Logger log = LoggerFactory.getLogger(ListingIndexReconcileJob.class);

    private final ListingIndexReconcileService reconcile;

    public ListingIndexReconcileJob(ListingIndexReconcileService reconcile) {
        this.reconcile = reconcile;
    }

    @Scheduled(cron = "${announce.listing.reconcile.cron:0 */5 * * * *}")
    public void retryPending() {
        reconcile.retryPending(reconcile.batch()).subscribe(r -> { }, e -> log.error("crawled listing index reconcile failed", e));
    }

    @Scheduled(cron = "${announce.listing.reconcile.daily-cron:0 15 4 * * *}")
    public void removeHidden() {
        reconcile.removeHidden(reconcile.batch()).subscribe(r -> { }, e -> log.error("crawled listing hidden-document sweep failed", e));
    }
}
