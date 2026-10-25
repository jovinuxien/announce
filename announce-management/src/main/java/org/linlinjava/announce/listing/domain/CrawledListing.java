package org.linlinjava.announce.listing.domain;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Map;
import java.util.Objects;

/**
 * A listing crawled from another site, as this service keeps it: the snippet and link-out data of a
 * {@link CrawledItem}, the derived location and category, the quality grade, the liveness verdicts, what the search
 * index holds for it ({@link IndexState}), what the source last said about it ({@link SourceStatus}) and the lifecycle
 * the crawler drives. It is never an announce: it has no owner here, enters no event store, and a click on it leaves
 * for {@link #url()}.
 *
 * <p>Lifecycle: ACTIVE while a fresh feed keeps seeing it; STALE once {@link #isStale} for
 * {@code announce.listing.stale-after} (out of the index, still clickable); GONE only after a verification (a status
 * spider saw it sold, ended or removed, or the url answers 404/410); back to ACTIVE (and re-indexed) when a fresh feed
 * or an AVAILABLE status check shows it again. Whether it is indexed depends on {@link #quality()} and the status
 * (see {@code announce.listing.index-grades}).
 */
public record CrawledListing(String id,
                             ListingSource source,
                             String externalId,
                             String url,
                             String contentHash,
                             ListingKind kind,
                             String title,
                             String brief,
                             String imageUrl,
                             BigDecimal price,
                             String currency,
                             ListingSaleType saleType,
                             LocalDateTime endsAt,
                             String sourceCategory,
                             Integer categoryId,
                             Map<String, String> attributes,
                             Address address,
                             Integer regionId,
                             LocalDateTime publishedAt,
                             LocalDateTime firstSeenAt,
                             LocalDateTime lastSeenAt,
                             ListingStatus status,
                             int clickCount,
                             ListingQuality quality,
                             LocalDateTime urlCheckedAt,
                             Boolean urlOk,
                             Boolean imageOk,
                             IndexState indexState,
                             LocalDateTime indexedAt,
                             SourceStatus sourceStatus,
                             LocalDateTime sourceCheckedAt) {

    public CrawledListing {
        indexState = indexState == null ? IndexState.NONE : indexState;
    }

    /**
     * A listing seen for the first time; graded from the item, image not yet checked, no document yet. The seen time
     * is the item's crawl time when the feed carries one, {@code now} otherwise.
     */
    public static CrawledListing firstSeen(CrawledItem item, Integer regionId, Integer categoryId, LocalDateTime now) {
        LocalDateTime seen = seenAt(item, now);
        return new CrawledListing(item.id(), item.source(), item.externalId(), item.url(), ContentHash.of(item), item.kind(),
                item.title(), item.brief(), item.imageUrl(), item.price(), item.currency(), item.saleType(), item.endsAt(),
                item.sourceCategory(), categoryId, item.attributes(), Address.parse(item.addressRaw()), regionId,
                item.publishedAt(), seen, seen, ListingStatus.ACTIVE, 0, ListingQuality.of(item), null, null, null,
                IndexState.NONE, null, null, null);
    }

    /**
     * The same listing seen again in a fresh feed with (possibly) new content: first seen, clicks, the liveness
     * columns, the index state and the source status are kept, status is ACTIVE, the seen time is the crawl time
     * (or {@code now}), the grade is recomputed. The image verdict is forgotten when the image url changed.
     */
    public CrawledListing seenAgain(CrawledItem item, Integer regionId, Integer categoryId, LocalDateTime now) {
        return refreshed(item, regionId, categoryId).withStatus(ListingStatus.ACTIVE).withLastSeenAt(seenAt(item, now));
    }

    /**
     * The same listing in a feed too old to prove anything ({@code announce.listing.max-feed-age}): the content is
     * taken over and regraded, but the status does not move and the seen time only advances to the crawl time when
     * that is later than what the row holds.
     */
    public CrawledListing refreshedFromOldFeed(CrawledItem item, Integer regionId, Integer categoryId) {
        CrawledListing l = refreshed(item, regionId, categoryId);
        return item.crawledAt() != null && item.crawledAt().isAfter(lastSeenAt) ? l.withLastSeenAt(item.crawledAt()) : l;
    }

    private CrawledListing refreshed(CrawledItem item, Integer regionId, Integer categoryId) {
        Boolean image = Objects.equals(imageUrl, item.imageUrl()) ? imageOk : null;
        CrawledListing l = new CrawledListing(id, source, externalId, item.url(), ContentHash.of(item), item.kind(),
                item.title(), item.brief(), item.imageUrl(), item.price(), item.currency(), item.saleType(), item.endsAt(),
                item.sourceCategory(), categoryId, item.attributes(), Address.parse(item.addressRaw()), regionId,
                item.publishedAt(), firstSeenAt, lastSeenAt, status, clickCount, null, urlCheckedAt, urlOk, image,
                indexState, indexedAt, sourceStatus, sourceCheckedAt);
        return l.withQuality(ListingQuality.of(l));
    }

    /** The row's content as a feed item (no crawl time), for a status check that corrects price, currency or auction end. */
    public CrawledItem toItem() {
        return new CrawledItem(source, externalId, url, kind, title, brief, imageUrl, price, currency, saleType, endsAt,
                sourceCategory, attributes, address.raw(), publishedAt, null);
    }

    /**
     * A status check saw the ad available at {@code checkedAt}, possibly at another price or auction end: ACTIVE,
     * seen now, content hash and grade recomputed, {@code source_status} AVAILABLE.
     */
    public CrawledListing availableAt(LocalDateTime checkedAt, BigDecimal newPrice, String newCurrency, LocalDateTime newEndsAt) {
        CrawledItem base = toItem();
        CrawledItem corrected = new CrawledItem(base.source(), base.externalId(), base.url(), base.kind(), base.title(), base.brief(),
                base.imageUrl(), newPrice == null ? base.price() : newPrice, newCurrency == null ? base.currency() : newCurrency,
                base.saleType(), newEndsAt == null ? base.endsAt() : newEndsAt, base.sourceCategory(), base.attributes(),
                base.addressRaw(), base.publishedAt(), checkedAt);
        return seenAgain(corrected, regionId, categoryId, checkedAt).withSourceStatus(SourceStatus.AVAILABLE, checkedAt);
    }

    /** The outcome of a liveness check: verdicts recorded, grade recomputed (a dead image downgrades). */
    public CrawledListing checked(LocalDateTime at, Boolean urlVerdict, Boolean imageVerdict) {
        CrawledListing l = new CrawledListing(id, source, externalId, url, contentHash, kind, title, brief, imageUrl, price,
                currency, saleType, endsAt, sourceCategory, categoryId, attributes, address, regionId, publishedAt,
                firstSeenAt, lastSeenAt, status, clickCount, quality, at, urlVerdict, imageVerdict,
                indexState, indexedAt, sourceStatus, sourceCheckedAt);
        return l.withQuality(ListingQuality.of(l));
    }

    /** Rows imported before grading existed carry no grade; this computes it from what the row holds. */
    public CrawledListing graded() {
        return quality == null ? withQuality(ListingQuality.of(this)) : this;
    }

    /** True when the feed content differs from what this row holds. */
    public boolean contentChanged(CrawledItem item) {
        return !contentHash.equals(ContentHash.of(item));
    }

    /** True when the price, currency or auction end a status check reports differ from the row (nulls mean "not reported"). */
    public boolean priceChanged(BigDecimal newPrice, String newCurrency, LocalDateTime newEndsAt) {
        return (newPrice != null && (price == null || newPrice.compareTo(price) != 0))
                || (newCurrency != null && !newCurrency.equalsIgnoreCase(currency))
                || (newEndsAt != null && !newEndsAt.equals(endsAt));
    }

    /** Seen in a fresh feed: the only status that reaches the index. */
    public boolean isActive() {
        return status == ListingStatus.ACTIVE;
    }

    /** ACTIVE or STALE: the ad may well be live, so {@code /out/{id}} redirects. */
    public boolean isClickable() {
        return status != ListingStatus.GONE;
    }

    /** Not seen for longer than the grace period. */
    public boolean isStale(LocalDateTime now, Duration staleAfter) {
        return lastSeenAt.isBefore(now.minus(staleAfter));
    }

    public CrawledListing stale() {
        return withStatus(ListingStatus.STALE);
    }

    public CrawledListing gone() {
        return withStatus(ListingStatus.GONE);
    }

    public CrawledListing withQuality(ListingQuality q) {
        return new CrawledListing(id, source, externalId, url, contentHash, kind, title, brief, imageUrl, price, currency,
                saleType, endsAt, sourceCategory, categoryId, attributes, address, regionId, publishedAt, firstSeenAt,
                lastSeenAt, status, clickCount, q, urlCheckedAt, urlOk, imageOk, indexState, indexedAt, sourceStatus, sourceCheckedAt);
    }

    public CrawledListing withStatus(ListingStatus s) {
        return new CrawledListing(id, source, externalId, url, contentHash, kind, title, brief, imageUrl, price, currency,
                saleType, endsAt, sourceCategory, categoryId, attributes, address, regionId, publishedAt, firstSeenAt,
                lastSeenAt, s, clickCount, quality, urlCheckedAt, urlOk, imageOk, indexState, indexedAt, sourceStatus, sourceCheckedAt);
    }

    public CrawledListing withIndexState(IndexState s, LocalDateTime at) {
        return new CrawledListing(id, source, externalId, url, contentHash, kind, title, brief, imageUrl, price, currency,
                saleType, endsAt, sourceCategory, categoryId, attributes, address, regionId, publishedAt, firstSeenAt,
                lastSeenAt, status, clickCount, quality, urlCheckedAt, urlOk, imageOk, s,
                s == IndexState.INDEXED ? at : indexedAt, sourceStatus, sourceCheckedAt);
    }

    public CrawledListing withSourceStatus(SourceStatus s, LocalDateTime at) {
        return new CrawledListing(id, source, externalId, url, contentHash, kind, title, brief, imageUrl, price, currency,
                saleType, endsAt, sourceCategory, categoryId, attributes, address, regionId, publishedAt, firstSeenAt,
                lastSeenAt, status, clickCount, quality, urlCheckedAt, urlOk, imageOk, indexState, indexedAt, s, at);
    }

    private CrawledListing withLastSeenAt(LocalDateTime at) {
        return new CrawledListing(id, source, externalId, url, contentHash, kind, title, brief, imageUrl, price, currency,
                saleType, endsAt, sourceCategory, categoryId, attributes, address, regionId, publishedAt, firstSeenAt,
                at, status, clickCount, quality, urlCheckedAt, urlOk, imageOk, indexState, indexedAt, sourceStatus, sourceCheckedAt);
    }

    private static LocalDateTime seenAt(CrawledItem item, LocalDateTime now) {
        return item.crawledAt() == null ? now : item.crawledAt();
    }
}
