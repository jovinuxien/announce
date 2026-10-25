package org.linlinjava.announce.listing.application;

import org.linlinjava.announce.listing.domain.CrawledListingRepository;
import org.linlinjava.announce.listing.domain.IndexState;
import org.linlinjava.announce.listing.domain.InventoryCount;
import org.linlinjava.announce.listing.domain.ListingImportRun;
import org.linlinjava.announce.listing.domain.ListingImportRunRepository;
import org.linlinjava.announce.listing.domain.ListingSource;
import org.linlinjava.announce.listing.domain.ListingStatus;
import org.linlinjava.announce.listing.domain.SourceStatus;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Builds the per-source inventory from the read model only (one grouped count query plus the latest run per source). */
@Service
public class ListingInventoryService {

    static final String UNGRADED = "UNGRADED";
    static final String UNCHECKED = "UNCHECKED";

    private final CrawledListingRepository listings;
    private final ListingImportRunRepository runs;
    private final IndexGating gating;

    public ListingInventoryService(CrawledListingRepository listings, ListingImportRunRepository runs, IndexGating gating) {
        this.listings = listings;
        this.runs = runs;
        this.gating = gating;
    }

    public Mono<ListingInventory> inventory() {
        return listings.inventoryCounts().collectList()
                .flatMap(counts -> Flux.fromArray(ListingSource.values())
                        .concatMap(source -> runs.latest(source).map(Optional::of).defaultIfEmpty(Optional.empty())
                                .map(run -> block(source, counts, run.orElse(null))))
                        .collectList())
                .map(ListingInventory::new);
    }

    private ListingInventory.SourceInventory block(ListingSource source, List<InventoryCount> counts, ListingImportRun run) {
        long active = 0, stale = 0, gone = 0, missingImage = 0, deadLink = 0, checked = 0, indexable = 0, indexed = 0;
        LocalDateTime lastCheck = null;
        Map<String, Long> grades = new LinkedHashMap<>();
        grades.put("GOOD", 0L);
        grades.put("WEAK", 0L);
        grades.put("REJECT", 0L);
        grades.put(UNGRADED, 0L);
        Map<String, Long> indexStates = new LinkedHashMap<>();
        for (IndexState s : IndexState.values()) {
            indexStates.put(s.name(), 0L);
        }
        Map<String, Long> sourceStatuses = new LinkedHashMap<>();
        for (SourceStatus s : SourceStatus.values()) {
            sourceStatuses.put(s.name(), 0L);
        }
        sourceStatuses.put(UNCHECKED, 0L);
        for (InventoryCount c : counts) {
            if (c.source() != source) {
                continue;
            }
            indexStates.merge(c.indexState().name(), c.total(), Long::sum);
            sourceStatuses.merge(c.sourceStatus() == null ? UNCHECKED : c.sourceStatus().name(), c.total(), Long::sum);
            if (c.indexState() == IndexState.INDEXED) {
                indexed += c.total();
            }
            if (c.lastSourceCheck() != null && (lastCheck == null || c.lastSourceCheck().isAfter(lastCheck))) {
                lastCheck = c.lastSourceCheck();
            }
            if (c.status() == ListingStatus.ACTIVE) {
                active += c.total();
                missingImage += c.missingImage();
                checked += c.checked();
                grades.merge(c.grade() == null ? UNGRADED : c.grade().name(), c.total(), Long::sum);
                if (c.grade() != null && gating.grades().contains(c.grade())) {
                    indexable += c.total();
                }
            } else if (c.status() == ListingStatus.STALE) {
                stale += c.total();
            } else {
                gone += c.total();
                deadLink += c.deadLink();
            }
        }
        return new ListingInventory.SourceInventory(source, source.domain(), active, stale, gone, grades, missingImage, deadLink, checked,
                indexStates, indexable, indexed, indexable - indexed, sourceStatuses, lastCheck, run);
    }
}
