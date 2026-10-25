package org.linlinjava.announce.listing.application;

import org.linlinjava.announce.listing.domain.CrawledListing;
import org.linlinjava.announce.listing.domain.CrawledListingRepository;
import org.linlinjava.announce.listing.domain.IndexState;
import org.linlinjava.announce.search.SearchIndexer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

import java.time.Clock;
import java.time.LocalDateTime;

/**
 * The only way a crawled listing's document reaches or leaves the search index. Every call is bracketed in the
 * table: {@code index_state} goes to PENDING_INDEX / PENDING_REMOVE before the indexer is called and to INDEXED /
 * NONE once the call succeeded. A failed call is logged and left PENDING_*; there is no retry here, the
 * {@link ListingIndexReconcileService} is the retry. So the table always says what the index may hold, and a drift
 * between the two is a PENDING_* row, never a silent one.
 */
@Component
public class ListingIndexWriter {

    private static final Logger log = LoggerFactory.getLogger(ListingIndexWriter.class);

    private final CrawledListingRepository listings;
    private final SearchIndexer indexer;
    private final IndexGating gating;
    private final Clock clock;

    public ListingIndexWriter(CrawledListingRepository listings, SearchIndexer indexer, IndexGating gating, Clock clock) {
        this.listings = listings;
        this.indexer = indexer;
        this.gating = gating;
        this.clock = clock;
    }

    /** Indexes the row when it may be shown ({@link IndexGating}), otherwise removes its document if it may hold one. */
    public Mono<IndexOutcome> apply(CrawledListing l) {
        return gating.indexable(l) ? index(l) : remove(l);
    }

    /** Pushes the document of a row that may be shown. */
    public Mono<IndexOutcome> index(CrawledListing l) {
        LocalDateTime now = LocalDateTime.now(clock);
        ListingDocument doc = ListingDocument.of(l);
        return listings.markIndexState(l.id(), IndexState.PENDING_INDEX, now)
                .then(indexer.index(doc.id(), doc.data()))
                .then(listings.markIndexState(l.id(), IndexState.INDEXED, LocalDateTime.now(clock)))
                .thenReturn(IndexOutcome.INDEXED)
                .onErrorResume(e -> {
                    log.warn("listing {} stored but not indexed (left PENDING_INDEX for the reconcile job): {}", l.id(), e.toString());
                    return Mono.just(IndexOutcome.FAILED);
                });
    }

    /** Deletes the document of a row that may not be shown; nothing happens when the table says there is none. */
    public Mono<IndexOutcome> remove(CrawledListing l) {
        if (!l.indexState().mayHoldDocument()) {
            return Mono.just(IndexOutcome.SKIPPED);
        }
        LocalDateTime now = LocalDateTime.now(clock);
        return listings.markIndexState(l.id(), IndexState.PENDING_REMOVE, now)
                .then(indexer.remove(l.id()))
                .then(listings.markIndexState(l.id(), IndexState.NONE, LocalDateTime.now(clock)))
                .thenReturn(IndexOutcome.REMOVED)
                .onErrorResume(e -> {
                    log.warn("listing {} document not removed (left PENDING_REMOVE for the reconcile job): {}", l.id(), e.toString());
                    return Mono.just(IndexOutcome.FAILED);
                });
    }
}
