package org.linlinjava.announce.listing.application;

import org.linlinjava.announce.listing.domain.Address;
import org.linlinjava.announce.listing.domain.CrawledItem;
import org.linlinjava.announce.listing.domain.CrawledListing;
import org.linlinjava.announce.listing.domain.CrawledListingRepository;
import org.linlinjava.announce.listing.domain.ListingCategoryMapping;
import org.linlinjava.announce.listing.domain.ListingFeedParser;
import org.linlinjava.announce.listing.domain.ListingImportRun;
import org.linlinjava.announce.listing.domain.ListingImportRunRepository;
import org.linlinjava.announce.listing.domain.ListingSource;
import org.linlinjava.announce.listing.domain.RegionLookup;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Upserts crawled items into {@code crawled_listing} and keeps the search index in step through
 * {@link ListingIndexWriter}. Transport-agnostic: the core takes a {@link Flux} of normalised items, so a file (today,
 * via the Spring Integration polling flow and the admin endpoint) or a Kafka topic (later) feed the same path.
 *
 * <p>The list page a spider just parsed is the proof that a listing is available, so only a fresh item (crawl time
 * within {@code announce.listing.max-feed-age}, or no crawl time at all) can make a row ACTIVE and indexed. Per fresh
 * item: unknown id -> insert, grade, index when the grade passes {@link IndexGating}; known, ACTIVE and unchanged ->
 * touch {@code last_seen_at} only; known with a different content hash, or STALE / GONE -> overwrite, back to ACTIVE,
 * regrade, index (or drop the document when the grade no longer passes). An item from an old feed never promotes a
 * row or reaches the index: a new id is stored STALE, a known row takes the content only when the feed is newer than
 * the row's last sighting. Items are processed one at a time, in feed order, so the
 * same run is safe to repeat: the second pass touches every row and indexes nothing. A file import is recorded in
 * {@code listing_import_run} for the inventory.
 */
@Service
public class ListingImportService {

    private static final Logger log = LoggerFactory.getLogger(ListingImportService.class);

    private final CrawledListingRepository listings;
    private final ListingImportRunRepository runs;
    private final ListingCategoryMapping categories;
    private final RegionLookup regions;
    private final ListingIndexWriter index;
    private final Map<ListingSource, ListingFeedParser> parsers = new EnumMap<>(ListingSource.class);
    private final Duration maxFeedAge;
    private final Clock clock;

    public ListingImportService(CrawledListingRepository listings, ListingImportRunRepository runs, ListingCategoryMapping categories,
                                RegionLookup regions, ListingIndexWriter index, List<ListingFeedParser> parsers,
                                @Value("${announce.listing.max-feed-age:P1D}") Duration maxFeedAge, Clock clock) {
        this.listings = listings;
        this.runs = runs;
        this.categories = categories;
        this.regions = regions;
        this.index = index;
        parsers.forEach(p -> this.parsers.put(p.source(), p));
        this.maxFeedAge = maxFeedAge;
        this.clock = clock;
    }

    public Duration maxFeedAge() {
        return maxFeedAge;
    }

    /** Parses one feed file of a source, imports its items and records the run. */
    public Mono<ImportReport> importFile(ListingSource source, Path file) {
        ListingFeedParser parser = parsers.get(source);
        if (parser == null) {
            return Mono.error(new IllegalArgumentException("no feed parser for source " + source));
        }
        log.info("importing {} feed {}", source, file);
        LocalDateTime started = LocalDateTime.now(clock);
        return importItems(parser.parse(file))
                .flatMap(r -> runs.record(new ListingImportRun(source, file.toString(), started, LocalDateTime.now(clock),
                        r.seen(), r.inserted(), r.updated(), r.unchanged(), r.rejected(), r.good(), r.weak(), r.reject())).thenReturn(r))
                .doOnNext(r -> log.info("imported {} feed {}: {}", source, file.getFileName(), r));
    }

    /** Imports normalised items from any transport. */
    public Mono<ImportReport> importItems(Flux<CrawledItem> items) {
        return items.concatMap(this::importOne)
                .reduce(ImportReport.EMPTY, ImportReport::plus);
    }

    Mono<ImportReport> importOne(CrawledItem item) {
        LocalDateTime now = LocalDateTime.now(clock);
        boolean fresh = item.isFresh(now.minus(maxFeedAge));
        return listings.findById(item.id())
                .map(Optional::of).defaultIfEmpty(Optional.empty())
                .flatMap(existing -> {
                    if (existing.isEmpty()) {
                        return resolve(item, now, null)
                                .map(l -> fresh ? l : l.stale())
                                .flatMap(l -> listings.save(l).then(fresh ? index.apply(l) : Mono.just(IndexOutcome.SKIPPED))
                                        .map(outcome -> ImportReport.oneInserted(l.quality(), outcome, !fresh)));
                    }
                    CrawledListing row = existing.get();
                    boolean newerThanRow = item.crawledAt() == null || item.crawledAt().isAfter(row.lastSeenAt());
                    if (!row.contentChanged(item) && (row.isActive() || !fresh) || !fresh && !newerThanRow) {
                        // nothing new: a fresh feed confirms an ACTIVE row; an old feed confirms nothing and never
                        // overwrites a row that was seen after the feed was crawled
                        Mono<Void> touch = fresh ? listings.touchSeen(row.id(), seenAt(item, now)) : Mono.empty();
                        return touch.thenReturn(ImportReport.oneUnchanged(!fresh));
                    }
                    return resolve(item, now, row)
                            .flatMap(l -> listings.save(l).then(index.apply(l))
                                    .map(outcome -> ImportReport.oneUpdated(l.quality(), outcome, !fresh)));
                })
                .onErrorResume(e -> {
                    log.warn("listing {} rejected: {}", item.id(), e.toString());
                    return Mono.just(ImportReport.oneRejected());
                });
    }

    private Mono<CrawledListing> resolve(CrawledItem item, LocalDateTime now, CrawledListing existing) {
        Address address = Address.parse(item.addressRaw());
        Mono<Optional<Integer>> region = address.city() == null ? Mono.just(Optional.empty())
                : regions.regionIdByCity(address.city()).map(Optional::of).defaultIfEmpty(Optional.empty());
        Mono<Optional<Integer>> category = item.sourceCategory() == null ? Mono.just(Optional.empty())
                : categories.categoryFor(item.source(), item.sourceCategory()).map(Optional::of).defaultIfEmpty(Optional.empty());
        boolean fresh = item.isFresh(now.minus(maxFeedAge));
        return Mono.zip(region, category).map(t -> {
            Integer regionId = t.getT1().orElse(null);
            Integer categoryId = t.getT2().orElse(null);
            if (existing == null) {
                return CrawledListing.firstSeen(item, regionId, categoryId, now);
            }
            return fresh ? existing.seenAgain(item, regionId, categoryId, now) : existing.refreshedFromOldFeed(item, regionId, categoryId);
        });
    }

    private static LocalDateTime seenAt(CrawledItem item, LocalDateTime now) {
        return item.crawledAt() == null ? now : item.crawledAt();
    }
}
