package org.linlinjava.announce.listing.domain;

import reactor.core.publisher.Flux;

import java.nio.file.Path;

/** Reads a {@code listing-status/1} feed file (one JSON object per line) into status lines. */
public interface ListingStatusParser {

    Flux<ListingStatusLine> parse(ListingSource source, Path file);
}
