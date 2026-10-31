package org.linlinjava.announce.listing.domain;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Objects;

/**
 * One line of the {@code listing-status/1} feed a status spider writes after fetching an item page: what the source
 * says about the listing now. {@code price}, {@code currency} and {@code endsAt} are optional refinements.
 */
public record ListingStatusLine(ListingSource source,
                                String externalId,
                                String url,
                                SourceStatus status,
                                BigDecimal price,
                                String currency,
                                LocalDateTime endsAt,
                                LocalDateTime checkedAt) {

    public ListingStatusLine {
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(status, "status");
        if (externalId == null || externalId.isBlank()) {
            throw new IllegalArgumentException("externalId is required");
        }
    }

    /** The row and document id, {@code {source}-{external_id}}. */
    public String id() {
        return source.facetValue() + "-" + externalId;
    }
}
