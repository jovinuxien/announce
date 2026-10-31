package org.linlinjava.announce.listing.application;

import org.linlinjava.announce.listing.domain.CrawledListingRepository;
import org.linlinjava.announce.listing.domain.IndexState;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.EnumSet;

/**
 * Repairs the difference between the table and the search index. {@link #retryPending(int)} (every few minutes)
 * takes the rows whose last index call was not confirmed (PENDING_INDEX, PENDING_REMOVE) and applies what the row
 * says now: indexed when it is ACTIVE with an indexable grade, removed otherwise. {@link #removeHidden(int)} (once a
 * day) deletes the document of every row that may not be shown but is still recorded INDEXED, which catches a state
 * the writer could not have left behind on its own (a hand edit, a restored table).
 */
@Service
public class ListingIndexReconcileService {

    private static final Logger log = LoggerFactory.getLogger(ListingIndexReconcileService.class);

    private final CrawledListingRepository listings;
    private final ListingIndexWriter index;
    private final IndexGating gating;
    private final int batch;

    public ListingIndexReconcileService(CrawledListingRepository listings, ListingIndexWriter index, IndexGating gating,
                                        @Value("${announce.listing.reconcile.batch:200}") int batch) {
        this.listings = listings;
        this.index = index;
        this.gating = gating;
        this.batch = batch;
    }

    public int batch() {
        return batch;
    }

    /** One batch of PENDING_INDEX then one of PENDING_REMOVE rows, least recently touched first; a failure moves the row to the end. */
    public Mono<ReconcileReport> retryPending(int limit) {
        return Flux.concat(listings.byIndexState(IndexState.PENDING_INDEX, limit), listings.byIndexState(IndexState.PENDING_REMOVE, limit))
                .concatMap(index::apply)
                .reduce(ReconcileReport.EMPTY, ReconcileReport::plusPending)
                .doOnNext(r -> { if (r.pending() > 0) log.info("index reconcile: {}", r); });
    }

    /** Every row that may not be shown but still holds a document, in batches over the whole table. */
    public Mono<ReconcileReport> removeHidden(int limit) {
        return removeHidden("", limit).doOnNext(r -> { if (r.hiddenRemoved() > 0 || r.failed() > 0) log.info("index reconcile (hidden rows): {}", r); });
    }

    private Mono<ReconcileReport> removeHidden(String afterId, int limit) {
        return listings.hiddenWithDocument(gating.grades(), EnumSet.of(IndexState.INDEXED), afterId, limit).collectList()
                .flatMap(rows -> Flux.fromIterable(rows)
                        .concatMap(index::remove)
                        .reduce(ReconcileReport.EMPTY, ReconcileReport::plusHidden)
                        .flatMap(r -> rows.size() < limit ? Mono.just(r) : removeHidden(rows.get(rows.size() - 1).id(), limit).map(r::plus)));
    }

    /** Both passes now (the admin trigger). */
    public Mono<ReconcileReport> reconcileAll() {
        return retryPending(batch).flatMap(p -> removeHidden(batch).map(p::plus));
    }
}
