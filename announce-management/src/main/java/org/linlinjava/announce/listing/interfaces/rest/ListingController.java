package org.linlinjava.announce.listing.interfaces.rest;

import org.linlinjava.announce.listing.application.ListingQueryService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;

/**
 * Public read of a crawled listing for the SPA page {@code /listing/{id}}: {@code GET /api/listings/{id}} answers the
 * row in any status (a GONE row lets the page say the ad is no longer available), 404 for an unknown id. No caller
 * identity is needed; the edge forwards it as a public GET like {@code /api/announces/**}.
 */
@RestController
@RequestMapping("/api/listings")
public class ListingController {

    private final ListingQueryService listings;

    public ListingController(ListingQueryService listings) {
        this.listings = listings;
    }

    @GetMapping("/{id}")
    public Mono<ListingResponse> view(@PathVariable String id) {
        return listings.view(id).map(ListingResponse::of);
    }
}
