package org.linlinjava.announce.listing.domain;

import java.time.LocalDateTime;

/**
 * One group of the inventory query: rows of a source with a status, a grade ({@code grade} null for rows imported
 * before grading existed), an index state and a source status ({@code sourceStatus} null when never checked), with how
 * many lack a usable image, how many have a dead link, how many were probed and the latest status check of the group.
 */
public record InventoryCount(ListingSource source, ListingStatus status, ListingGrade grade, IndexState indexState,
                             SourceStatus sourceStatus, long total, long missingImage, long deadLink, long checked,
                             LocalDateTime lastSourceCheck) {
}
