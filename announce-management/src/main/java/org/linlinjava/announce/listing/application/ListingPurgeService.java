package org.linlinjava.announce.listing.application;

import org.linlinjava.announce.listing.domain.CrawledListing;
import org.linlinjava.announce.listing.domain.CrawledListingRepository;
import org.linlinjava.announce.listing.domain.ListingStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;

/**
 * Hygiene: deletes GONE rows that no feed has shown for {@code olderThan} (measured on {@code last_seen_at}; there is
 * no gone-at column and {@code update_time} moves on bookkeeping). The document is removed first; a row whose removal
 * failed is kept (PENDING_REMOVE) so the reconcile job can still reach its document. Only GONE may be purged: an
 * ACTIVE or STALE row is a candidate the next feed or status check may confirm.
 */
@Service
public class ListingPurgeService {

    private static final Logger log = LoggerFactory.getLogger(ListingPurgeService.class);
    private static final int BATCH = 200;

    private final CrawledListingRepository listings;
    private final ListingIndexWriter index;
    private final Clock clock;

    public ListingPurgeService(CrawledListingRepository listings, ListingIndexWriter index, Clock clock) {
        this.listings = listings;
        this.index = index;
        this.clock = clock;
    }

    public Mono<PurgeReport> purge(ListingStatus status, Duration olderThan) {
        if (status != ListingStatus.GONE) {
            return Mono.error(new IllegalArgumentException("only GONE rows can be purged, not " + status));
        }
        if (olderThan == null || olderThan.isNegative()) {
            return Mono.error(new IllegalArgumentException("olderThan must be a positive duration"));
        }
        LocalDateTime before = LocalDateTime.now(clock).minus(olderThan);
        return purgeBatch(before).doOnNext(r -> log.info("purged GONE listings not seen since {}: {}", before, r));
    }

    private Mono<PurgeReport> purgeBatch(LocalDateTime before) {
        return listings.goneNotSeenSince(before, BATCH).collectList()
                .flatMap(rows -> Flux.fromIterable(rows)
                        .concatMap(this::purgeOne)
                        .reduce(PurgeReport.EMPTY, PurgeReport::plus)
                        .flatMap(r -> rows.size() < BATCH || r.deleted() == 0 ? Mono.just(r) : purgeBatch(before).map(r::plus)));
    }

    private Mono<PurgeReport> purgeOne(CrawledListing row) {
        return index.remove(row).flatMap(outcome -> outcome.isFailed()
                ? Mono.just(new PurgeReport(0, 1))
                : listings.delete(row.id()).thenReturn(new PurgeReport(1, 0)));
    }
}
