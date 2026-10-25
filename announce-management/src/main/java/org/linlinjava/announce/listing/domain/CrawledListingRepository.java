package org.linlinjava.announce.listing.domain;

import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.time.LocalDateTime;
import java.util.Set;

/** The {@code crawled_listing} table. */
public interface CrawledListingRepository {

    Mono<CrawledListing> findById(String id);

    /**
     * Inserts or overwrites the content, status, seen time and quality columns; first_seen_at, click_count, the
     * liveness columns, the index state and the source status of an existing row are kept.
     */
    Mono<Void> save(CrawledListing listing);

    /** The listing was seen again unchanged. */
    Mono<Void> touchSeen(String id, LocalDateTime seenAt);

    Mono<Void> updateStatus(String id, ListingStatus status, LocalDateTime now);

    /** Ids of ACTIVE rows whose last_seen_at is before {@code before}, oldest first. */
    Flux<String> staleIds(LocalDateTime before, int limit);

    /** ACTIVE rows in id order, one page. */
    Flux<CrawledListing> activePage(long offset, int limit);

    /** Adds one click; empty when the id is unknown. */
    Mono<CrawledListing> recordClick(String id, LocalDateTime now);

    /** ACTIVE and STALE rows least recently checked first, never-checked rows before all others. */
    Flux<CrawledListing> forLivenessCheck(int limit);

    /** Records a liveness check (url_checked_at, url_ok, image_ok). */
    Mono<Void> updateLiveness(String id, LocalDateTime checkedAt, Boolean urlOk, Boolean imageOk);

    /** Records a (re)computed grade and its issues. */
    Mono<Void> updateQuality(String id, ListingQuality quality, LocalDateTime now);

    /** Records what the index is about to hold, or holds, for the row ({@link IndexState#INDEXED} also stamps indexed_at). */
    Mono<Void> markIndexState(String id, IndexState state, LocalDateTime now);

    /** Rows in one index state, least recently touched first. */
    Flux<CrawledListing> byIndexState(IndexState state, int limit);

    /**
     * Rows that may not be shown (not ACTIVE, or a grade outside {@code grades}) but whose index state is one of
     * {@code states}; keyset page after {@code afterId} in id order.
     */
    Flux<CrawledListing> hiddenWithDocument(Set<ListingGrade> grades, Set<IndexState> states, String afterId, int limit);

    /** ACTIVE and STALE rows of a source due for a status check: STALE first, then least recently checked (never first). */
    Flux<CrawledListing> forStatusCheck(ListingSource source, int limit);

    /** Records what a status check saw on the source page. */
    Mono<Void> updateSourceStatus(String id, SourceStatus status, LocalDateTime checkedAt);

    /** GONE rows whose last_seen_at is before {@code before}, in id order. */
    Flux<CrawledListing> goneNotSeenSince(LocalDateTime before, int limit);

    Mono<Void> delete(String id);

    /** Counts per source, status, grade, index state and source status for the inventory. */
    Flux<InventoryCount> inventoryCounts();
}
