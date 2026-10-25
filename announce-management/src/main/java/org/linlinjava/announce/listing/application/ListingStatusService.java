package org.linlinjava.announce.listing.application;

import org.linlinjava.announce.listing.domain.CrawledListing;
import org.linlinjava.announce.listing.domain.CrawledListingRepository;
import org.linlinjava.announce.listing.domain.IndexState;
import org.linlinjava.announce.listing.domain.ListingSource;
import org.linlinjava.announce.listing.domain.ListingStatus;
import org.linlinjava.announce.listing.domain.ListingStatusLine;
import org.linlinjava.announce.listing.domain.ListingStatusParser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.nio.file.Path;
import java.time.Clock;
import java.time.LocalDateTime;

/**
 * Applies what the status spiders saw on the item pages ({@code listing-status/1} feed). AVAILABLE: the row is ACTIVE
 * again (it may have been STALE or GONE), {@code last_seen_at} is the check time, a reported price, currency or
 * auction end that differs replaces the row's and recomputes the content hash, and the document is (re)indexed when
 * the row was not INDEXED or the price moved. SOLD, ENDED, REMOVED: the row is GONE and its document leaves the index.
 * Every verdict is recorded in {@code source_status} / {@code source_checked_at}. Transport-agnostic like the importer.
 */
@Service
public class ListingStatusService {

    private static final Logger log = LoggerFactory.getLogger(ListingStatusService.class);

    private final CrawledListingRepository listings;
    private final ListingIndexWriter index;
    private final ListingStatusParser parser;
    private final Clock clock;

    public ListingStatusService(CrawledListingRepository listings, ListingIndexWriter index, ListingStatusParser parser, Clock clock) {
        this.listings = listings;
        this.index = index;
        this.parser = parser;
        this.clock = clock;
    }

    public Mono<StatusReport> applyFile(ListingSource source, Path file) {
        log.info("applying {} status feed {}", source, file);
        return apply(parser.parse(source, file)).doOnNext(r -> log.info("applied {} status feed {}: {}", source, file.getFileName(), r));
    }

    public Mono<StatusReport> apply(Flux<ListingStatusLine> lines) {
        return lines.concatMap(this::applyOne).reduce(StatusReport.EMPTY, StatusReport::plus);
    }

    Mono<StatusReport> applyOne(ListingStatusLine line) {
        LocalDateTime checkedAt = line.checkedAt() == null ? LocalDateTime.now(clock) : line.checkedAt();
        return listings.findById(line.id())
                .flatMap(row -> line.status().isGone() ? gone(row, line, checkedAt) : available(row, line, checkedAt))
                .defaultIfEmpty(StatusReport.oneUnknown())
                .onErrorResume(e -> {
                    log.warn("status line for {} rejected: {}", line.id(), e.toString());
                    return Mono.just(StatusReport.oneRejected());
                });
    }

    private Mono<StatusReport> gone(CrawledListing row, ListingStatusLine line, LocalDateTime checkedAt) {
        return listings.updateStatus(row.id(), ListingStatus.GONE, checkedAt)
                .then(listings.updateSourceStatus(row.id(), line.status(), checkedAt))
                .then(index.remove(row.gone()))
                .map(outcome -> StatusReport.one(line.status(), false, false, outcome));
    }

    private Mono<StatusReport> available(CrawledListing row, ListingStatusLine line, LocalDateTime checkedAt) {
        boolean priceChanged = row.priceChanged(line.price(), line.currency(), line.endsAt());
        boolean reactivated = !row.isActive();
        CrawledListing live = row.availableAt(checkedAt, line.price(), line.currency(), line.endsAt());
        Mono<Void> stored = listings.save(live).then(listings.updateSourceStatus(row.id(), line.status(), checkedAt));
        boolean reindex = reactivated || priceChanged || row.indexState() != IndexState.INDEXED;
        Mono<IndexOutcome> indexed = reindex ? index.apply(live) : Mono.just(IndexOutcome.SKIPPED);
        return stored.then(indexed).map(outcome -> StatusReport.one(line.status(), reactivated, priceChanged, outcome));
    }
}
