package org.linlinjava.announce.listing.application;

import org.linlinjava.announce.listing.domain.CrawledListingRepository;
import org.linlinjava.announce.listing.domain.ListingStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;

/**
 * Marks ACTIVE listings no fresh feed has shown for {@code announce.listing.stale-after} (default 2 days) STALE and
 * removes their documents. "Not seen" is not "gone": the ad may well be live, so {@code /out/{id}} keeps redirecting
 * and only a verification (status spider, 404/410) sets GONE. A listing that shows up in a later feed or answers
 * AVAILABLE to a status check goes back to ACTIVE.
 */
@Service
public class ListingSweepService {

    private static final Logger log = LoggerFactory.getLogger(ListingSweepService.class);

    private final CrawledListingRepository listings;
    private final ListingIndexWriter index;
    private final Duration staleAfter;
    private final Clock clock;

    public ListingSweepService(CrawledListingRepository listings, ListingIndexWriter index,
                               @Value("${announce.listing.stale-after:P2D}") Duration staleAfter, Clock clock) {
        this.listings = listings;
        this.index = index;
        this.staleAfter = staleAfter;
        this.clock = clock;
    }

    public Duration staleAfter() {
        return staleAfter;
    }

    /** Number of listings set STALE in this pass (at most {@code limit}). */
    public Mono<Long> sweep(int limit) {
        LocalDateTime now = LocalDateTime.now(clock);
        return listings.staleIds(now.minus(staleAfter), limit)
                .concatMap(id -> listings.findById(id)
                        .flatMap(row -> listings.updateStatus(id, ListingStatus.STALE, now)
                                .then(index.remove(row.withStatus(ListingStatus.STALE)))
                                .thenReturn(id)))
                .count()
                .doOnNext(n -> { if (n > 0) log.info("{} crawled listings stale (not seen for {})", n, staleAfter); });
    }
}
