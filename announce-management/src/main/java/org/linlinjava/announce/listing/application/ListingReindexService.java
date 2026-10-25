package org.linlinjava.announce.listing.application;

import org.linlinjava.announce.listing.domain.CrawledListing;
import org.linlinjava.announce.listing.domain.CrawledListingRepository;
import org.linlinjava.announce.listing.domain.IndexState;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.EnumSet;

/**
 * Full pass over the crawled listings in batches, used after an index rebuild or when the table and the index are
 * suspected to disagree. First the documents of every row that may not be shown (not ACTIVE, or a grade outside
 * {@link IndexGating}) and whose index state is not a confirmed NONE are deleted; then every ACTIVE indexable row is
 * pushed again. Rows imported before grading existed are graded and stored on the way, so one reindex migrates them.
 */
@Service
public class ListingReindexService {

    private static final Logger log = LoggerFactory.getLogger(ListingReindexService.class);

    private final CrawledListingRepository listings;
    private final ListingIndexWriter index;
    private final IndexGating gating;
    private final int batch;
    private final Clock clock;

    public ListingReindexService(CrawledListingRepository listings, ListingIndexWriter index, IndexGating gating,
                                 @Value("${announce.listing.reindex.batch:500}") int batch, Clock clock) {
        this.listings = listings;
        this.index = index;
        this.gating = gating;
        this.batch = batch;
        this.clock = clock;
    }

    public Mono<ReindexReport> reindex() {
        return removeHidden("").flatMap(removed -> indexActive(0).map(removed::plus))
                .doOnNext(r -> log.info("reindexed crawled listings: {}", r));
    }

    /** Documents of rows that may not be shown, keyset over the id so a row whose state changes under us is not re-read. */
    private Mono<ReindexReport> removeHidden(String afterId) {
        return listings.hiddenWithDocument(gating.grades(), EnumSet.of(IndexState.INDEXED, IndexState.PENDING_INDEX, IndexState.PENDING_REMOVE), afterId, batch)
                .collectList()
                .flatMap(rows -> Flux.fromIterable(rows)
                        .concatMap(index::remove)
                        .reduce(ReindexReport.EMPTY, ReindexReport::plus)
                        .flatMap(r -> rows.size() < batch ? Mono.just(r)
                                : removeHidden(rows.get(rows.size() - 1).id()).map(r::plus)));
    }

    private Mono<ReindexReport> indexActive(long offset) {
        return listings.activePage(offset, batch).collectList()
                .flatMap(rows -> Flux.fromIterable(rows)
                        .concatMap(this::reindexOne)
                        .reduce(ReindexReport.EMPTY, ReindexReport::plus)
                        .flatMap(r -> rows.size() < batch ? Mono.just(r) : indexActive(offset + batch).map(r::plus)));
    }

    private Mono<IndexOutcome> reindexOne(CrawledListing row) {
        CrawledListing l = row.graded();
        Mono<Void> grade = l == row ? Mono.empty() : listings.updateQuality(l.id(), l.quality(), LocalDateTime.now(clock));
        return grade.then(gating.indexable(l) ? index.index(l) : index.remove(l));
    }
}
