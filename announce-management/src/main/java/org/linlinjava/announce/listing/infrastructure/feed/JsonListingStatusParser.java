package org.linlinjava.announce.listing.infrastructure.feed;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.linlinjava.announce.listing.domain.ListingSource;
import org.linlinjava.announce.listing.domain.ListingStatusLine;
import org.linlinjava.announce.listing.domain.ListingStatusParser;
import org.linlinjava.announce.listing.domain.SourceStatus;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;

import java.nio.file.Path;
import java.util.Locale;

/**
 * The {@code "schema": "listing-status/1"} feed the status spiders write, one flat object per line:
 * {@code source, externalId, url, status (AVAILABLE | SOLD | ENDED | REMOVED), price, currency, endsAt, checkedAt}.
 * A line of another source or without the schema marker is an error for that line (the service counts it rejected).
 */
@Component
public class JsonListingStatusParser implements ListingStatusParser {

    public static final String SCHEMA = "listing-status/1";

    private final JsonFeedReader reader;

    public JsonListingStatusParser(ObjectMapper mapper) {
        this.reader = new JsonFeedReader(mapper);
    }

    @Override
    public Flux<ListingStatusLine> parse(ListingSource source, Path file) {
        return reader.read(file).map(n -> toLine(source, n));
    }

    public static ListingStatusLine toLine(ListingSource source, JsonNode n) {
        JsonNode schema = n.get("schema");
        if (schema == null || !schema.isTextual() || !schema.asText().startsWith(SCHEMA)) {
            throw new IllegalArgumentException("not a " + SCHEMA + " line");
        }
        String declared = FeedFields.text(n, "source");
        if (declared != null && !declared.equalsIgnoreCase(source.name())) {
            throw new IllegalArgumentException("line of source " + declared + " in a " + source + " status feed");
        }
        String status = FeedFields.text(n, "status");
        if (status == null) {
            throw new IllegalArgumentException("status line without status");
        }
        String currency = FeedFields.text(n, "currency");
        return new ListingStatusLine(source, FeedFields.text(n, "externalId"), FeedFields.text(n, "url"),
                SourceStatus.valueOf(status.toUpperCase(Locale.ROOT)), FeedFields.amount(FeedFields.text(n, "price")),
                currency == null ? null : currency.toUpperCase(Locale.ROOT), FeedFields.dateTime(FeedFields.text(n, "endsAt")),
                FeedFields.dateTime(FeedFields.text(n, "checkedAt")));
    }
}
