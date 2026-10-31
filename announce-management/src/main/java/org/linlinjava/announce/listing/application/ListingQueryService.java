package org.linlinjava.announce.listing.application;

import org.linlinjava.announce.listing.domain.CrawledListing;
import org.linlinjava.announce.listing.domain.CrawledListingRepository;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

/** Public read of one crawled listing ({@code GET /api/listings/{id}}): any status, so the SPA can say "no longer available". */
@Service
public class ListingQueryService {

    private final CrawledListingRepository listings;

    public ListingQueryService(CrawledListingRepository listings) {
        this.listings = listings;
    }

    public Mono<CrawledListing> view(String id) {
        return listings.findById(id).switchIfEmpty(Mono.error(() -> new ListingNotFoundException(id)));
    }
}
