package org.linlinjava.announce.listing.application;

import org.linlinjava.announce.listing.domain.ListingImportRun;
import org.linlinjava.announce.listing.domain.ListingSource;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * The answer of {@code GET /api/admin/listings/inventory}: one block per source. {@code active}, {@code stale} and
 * {@code gone} count the rows per status; {@code grades} the ACTIVE rows per grade ({@code UNGRADED} for rows imported
 * before grading existed); {@code missingImage} the ACTIVE rows without an image url or with a dead image;
 * {@code deadLink} the rows the liveness check set GONE; {@code checked} the ACTIVE rows probed at least once;
 * {@code indexStates} every row per {@code index_state}; {@code indexable} the ACTIVE rows whose grade passes the
 * gating, {@code indexed} the rows recorded INDEXED and {@code indexGap} their difference (zero when the table and the
 * index agree); {@code sourceStatuses} every row per last status-check verdict ({@code UNCHECKED} when never checked)
 * and {@code lastSourceCheck} the newest one; {@code lastImport} the latest recorded crawl import of the source (null when none).
 */
public record ListingInventory(List<SourceInventory> sources) {

    public record SourceInventory(ListingSource source, String domain, long active, long stale, long gone, Map<String, Long> grades,
                                  long missingImage, long deadLink, long checked, Map<String, Long> indexStates,
                                  long indexable, long indexed, long indexGap, Map<String, Long> sourceStatuses,
                                  LocalDateTime lastSourceCheck, ListingImportRun lastImport) {
    }
}
