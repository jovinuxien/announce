package org.linlinjava.announce.listing.application;

import org.linlinjava.announce.listing.domain.CrawledListing;
import org.linlinjava.announce.listing.domain.CrawledListingRepository;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

import java.time.Clock;
import java.time.LocalDateTime;

/** Resolves {@code /out/{id}}: counts the click and answers with the listing to redirect to. */
@Service
public class ListingClickOutService {

    private final CrawledListingRepository listings;
    private final Clock clock;

    public ListingClickOutService(CrawledListingRepository listings, Clock clock) {
        this.listings = listings;
        this.clock = clock;
    }

    /**
     * The ACTIVE or STALE listing (the ad may well be live), its click counted; {@link ListingNotFoundException} for
     * an unknown id, {@link ListingGoneException} once a verification set it GONE.
     */
    public Mono<CrawledListing> clickOut(String id) {
        return listings.findById(id)
                .switchIfEmpty(Mono.error(() -> new ListingNotFoundException(id)))
                .flatMap(l -> l.isClickable() ? listings.recordClick(id, LocalDateTime.now(clock)).defaultIfEmpty(l)
                        : Mono.error(new ListingGoneException(id)));
    }
}
