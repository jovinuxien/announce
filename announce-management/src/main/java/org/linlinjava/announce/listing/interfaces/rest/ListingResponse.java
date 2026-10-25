package org.linlinjava.announce.listing.interfaces.rest;

import org.linlinjava.announce.listing.domain.CrawledListing;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Map;

/**
 * The public view of a crawled listing ({@code GET /api/listings/{id}}): the row without its quality issues, click count
 * and index bookkeeping. {@code status} tells the page whether to offer the click-out (ACTIVE, STALE) or say the ad is
 * no longer available (GONE); {@code domain} is what the page shows next to the "Open at ..." button.
 */
public record ListingResponse(String id, String source, String domain, String externalId, String kind, String title, String brief,
                              String imageUrl, BigDecimal price, String currency, String saleType, LocalDateTime endsAt,
                              String sourceCategory, Integer categoryId, Map<String, String> attributes, String city,
                              String postalCode, Integer regionId, LocalDateTime publishedAt, LocalDateTime firstSeenAt,
                              LocalDateTime lastSeenAt, String status, String qualityGrade, String sourceStatus,
                              LocalDateTime sourceCheckedAt) {

    public static ListingResponse of(CrawledListing l) {
        return new ListingResponse(l.id(), l.source().facetValue(), l.source().domain(), l.externalId(), l.kind().name(), l.title(),
                l.brief(), l.imageUrl(), l.price(), l.currency(), l.saleType().name(), l.endsAt(), l.sourceCategory(), l.categoryId(),
                l.attributes(), l.address().city(), l.address().postalCode(), l.regionId(), l.publishedAt(), l.firstSeenAt(),
                l.lastSeenAt(), l.status().name(), l.quality() == null ? null : l.quality().grade().name(),
                l.sourceStatus() == null ? null : l.sourceStatus().name(), l.sourceCheckedAt());
    }
}
