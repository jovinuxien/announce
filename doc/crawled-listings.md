# Crawled listings: dba.dk and tradera.com as a second search source

Status: implemented (2026-09-26, worktree `crawled-listings`); crawler, quality grade, liveness check and inventory
added 2026-10-17 (worktree `crawler-inventory`, plan in `doc/crawler-inventory-plan.md`). Module `announce-management`,
package `org.linlinjava.announce.listing`; schema in `db-reactive`; spiders in `crawler/`; index fields in
`docker/cqrs/application.indexer-service.yml`.

## 1. What a crawled listing is, and is not

Listings scraped from other classifieds sites are **not announces**. Nobody here owns them, they never enter the
event store or the `announce*` read models, and no command of the `Announce` aggregate knows about them. They are an
aggregator feed (the Trovit / Indeed model): the site keeps a **snippet and a link**, indexes it next to the local
announces so a search shows both, and a click on a hit leaves for the source page.

Legal stance, agreed 2026-09-25 and enforced in code:

- Only a snippet is stored and shown: `title`, `brief` truncated to 255 characters (`CrawledItem` truncates it,
  whatever the parser hands in), one image url, price, a few attributes. Never the full text.
- Images are hot-linked by url, never mirrored.
- The result links out through `GET /out/{id}` (302 to the source url); the frontend shows `external_url` only as a
  domain ("dba.dk"). Clicks are counted so the value of each source can be measured.
- A listing the source has taken down disappears from the index after a grace period and `/out/{id}` answers 410.

The two sub-contexts of the service share only `org.linlinjava.announce.search` (`SearchIndexer`); nothing under
`goods` imports `listing` or the other way round (`SubContextBoundariesTest` checks the sources).

## 2. Table `crawled_listing` (`db-reactive/sql/announce_table.sql`)

| column | meaning |
|---|---|
| `id` varchar(64) PK | `{source}-{external_id}` in lower case, e.g. `dba-1117479380`: the same listing always maps to the same row and the same index document |
| `source` | `DBA`, `TRADERA` (`ListingSource`; the facet value is the lower-case name) |
| `external_id` | the site's own id (dba: the `id-<digits>` url segment; tradera: `itemId`) |
| `url` varchar(1023) | canonical page url (query string and fragment stripped); the click-out target |
| `content_hash` char(64) | SHA-256 over title, brief, price, sale type, ends_at, attributes, image, address (`ContentHash`) |
| `kind` | `GOODS` today; `JOB` / `EVENT` when such sources are crawled |
| `title`, `brief` varchar(255) | the snippet |
| `image_url`, `price` decimal(10,2), `currency` char(3) | DKK for dba, SEK for tradera |
| `sale_type` | `FIXED_PRICE`, `AUCTION` (same names as goods, so the facet spans both) |
| `ends_at` | auction end (tradera) |
| `source_category` | the site's own path, e.g. `Cars/Private Car` |
| `category_id` | mapped `announce_category` of kind GOODS, through `listing_category_map`; null when unmapped |
| `attributes` JSON | name -> value strings: `km`, `model_year`, `dealer` for dba cars |
| `address_raw`, `postal_code`, `city`, `region_id` | `Address.parse` splits "6580 Vamdrup"; `region_id` is `announce_region` by city name, null when unknown (no geocoding) |
| `published_at` | publication time on the source, when the feed has it |
| `first_seen_at`, `last_seen_at` | when a feed (or an AVAILABLE status check) showed the listing: the crawl time of the feed item (`crawledAt`) when it carries one, the import time otherwise; `last_seen_at` drives the sweep and the purge |
| `status` | `ACTIVE` (seen in a fresh feed), `STALE` (not seen for `stale-after`; the ad may well be live, so it stays clickable but leaves the index), `GONE` (verified sold, ended or removed; section 3) |
| `click_count` | incremented by `/out/{id}` |
| `quality_grade`, `quality_issues` JSON | `GOOD`, `WEAK`, `REJECT` and the issue codes behind it (section 4a); null on rows imported before grading existed, filled by the next reindex |
| `url_checked_at`, `url_ok`, `image_ok` | the liveness check (section 4b): when the row was last probed, whether the source url answered (0 = 404/410, the row is GONE), whether the image answered (0 = dead, the grade is downgraded); null = never probed or unreachable |
| `index_state`, `indexed_at` | what the search index holds for the row, as the writer records it (section 6a): `NONE`, `INDEXED`, `PENDING_INDEX`, `PENDING_REMOVE`; `indexed_at` the last confirmed index call |
| `source_status`, `source_checked_at` | what the last status check saw on the item page (section 4c): `AVAILABLE`, `SOLD`, `ENDED`, `REMOVED` (the liveness probe writes REMOVED on 404/410) and when |
| `add_time`, `update_time` | |

Keys: unique (`source`, `external_id`); (`status`, `last_seen_at`) for the sweep; (`source`, `content_hash`);
(`status`, `url_checked_at`) for the liveness batch; (`index_state`) for the reconcile job; (`status`, `source_checked_at`)
for the recheck export. A database built before 2026-10-25 is upgraded with
`db-reactive/sql/migrations/2026-10-25_listing_availability.sql` (it also turns the age-only GONE rows into STALE and
marks the rows the liveness probe found dead as REMOVED).

`listing_import_run` records one row per imported feed file (source, file, started/finished, the `ImportReport`
counts including the grades); the inventory shows the latest row per source.

`listing_category_map` (`source`, `source_category`, `category_id`) maps a site's category path to a local goods
category. It is data: insert rows, no code changes. Nothing is seeded; an unmapped listing is indexed without
`category_ids` and still shows up through the `source` and `kind` facets.

Mappers: `CrawledListingMapper` (generated, plus hand-written `upsert`, `touchSeen`, `updateStatus`,
`selectStaleIds`, `incrementClickCount`, `selectForLivenessCheck`, `updateLiveness`, `updateQuality`,
`selectInventoryCounts`, `markIndexState`, `markIndexed`, `selectByIndexState`, `selectHiddenWithDocument`,
`selectForStatusCheck`, `updateSourceStatus`), `ListingImportRunMapper` and `ListingCategoryMapMapper`. Regenerate with
the `mbg` profile of `db-reactive/pom.xml` (swap a config restricted to the table into
`mybatis-generator/generatorConfig.xml`, the plugin ignores `-Dmybatis.generator.configurationFile`), then
`mybatis-generator/reactify_mapper.py`; the hand-written block at the end of the reactive XML and the matching Java
methods are lost by the generator, so save them first and append them again. `CrawledListingMapperTest` covers the
hand-written statements against the live database.

## 3. Domain and lifecycle (`listing.domain`)

- `CrawledItem`: the normalised shape a parser produces (source, external id, url, kind, title, brief, image,
  price, currency, sale type, ends at, source category, attributes, raw address, published at). Its constructor
  enforces the rules every source shares: required fields, brief and title truncated to 255, attributes sorted.
- `CrawledListing`: the row as the service keeps it. `firstSeen` for a new listing, `seenAgain` when a later fresh
  feed shows it (keeps `first_seen_at`, `click_count`, the liveness, index and source-status columns, sets ACTIVE),
  `refreshedFromOldFeed` (content only, no promotion), `availableAt` (an AVAILABLE status check, possibly at another
  price), `contentChanged` (hash compare), `isStale`, `isClickable`, `stale`, `gone`.
- Ports: `CrawledListingRepository`, `ListingCategoryMapping`, `RegionLookup`, `ListingFeedParser`.

Lifecycle (since 2026-10-25). The list page a spider has just parsed is the proof that a listing is available, so
only a fresh feed item makes a row ACTIVE and indexed: an item whose `crawledAt` is older than
`announce.listing.max-feed-age` (default `P1D`) is stored (a new id as STALE) but never promotes a row, never reaches
the index, and never overwrites a row that was seen after the feed was crawled. "Not seen" is not "gone":
`ListingSweepService` sets ACTIVE rows whose `last_seen_at` is older than `announce.listing.stale-after` (default
`P2D`) STALE and removes their documents (`ListingSweepJob`, `announce.listing.sweep.cron`, half past every hour);
a STALE row still redirects from `/out/{id}` because the ad may well be live (a spot check on 2026-10-25 found a
dba ad live a week after it had been swept GONE under the old rule). Only a verification sets GONE: a
`listing-status/1` line SOLD, ENDED or REMOVED from the status spiders (section 4c), or 404/410 from the liveness
probe (section 4b). A STALE or GONE listing that appears in a later fresh feed, or answers AVAILABLE to a status
check, goes back to ACTIVE and is indexed again, provided its grade (section 4a) passes. GONE rows that no feed has
shown for a month can be purged (section 5).

```
             fresh feed / AVAILABLE check                 not seen for stale-after
   (new) ───────────────────────────────► ACTIVE ─────────────────────────────────► STALE
                                            ▲  │                                      │
          fresh feed / AVAILABLE check      │  │  SOLD, ENDED, REMOVED (status spider)│
                                            └──┼──────────────── or 404/410 (probe) ──┤
                                               ▼                                      ▼
                                             GONE ◄───────────────────────────────────┘
                                               │  purge (olderThan on last_seen_at)
                                               ▼
                                           (deleted)
```

Only ACTIVE rows with an indexable grade are in the index; the table records what the index holds
(`index_state`, section 6a), so a STALE or GONE row is never served by the search page.

## 4. Feed format the importer expects

Since 2026-10-17 the spiders live in the repository (`crawler/`, section 11) and emit the importer's own shape,
**schema `crawled-item/2`**: one flat JSON object per line, one JSON-lines file per spider run named
`<source>_<yyyyMMddHHmm>.jsonl` (`dba_202610172301.jsonl`, `tradera_202610172301.jsonl`) in
`announce.listing.import.dir`. `CrawledItemV2Parser` reads a line of any source; the per-source parsers hand a line
over to it when it carries the `schema` marker, so legacy and v2 files import through the same path.

| field | type | meaning |
|---|---|---|
| `schema` | `"crawled-item/2"` | marks the line as v2 |
| `source` | `DBA`, `TRADERA` | optional; must match the file's source when present |
| `externalId` | string | the site's own id (digits of `/mobility/item/{id}` on dba, `data-item-card-id` on tradera) |
| `url` | string | the item page; query string and fragment are stripped on import |
| `title`, `brief` | string | the snippet; the pipeline truncates `brief` to 255 characters, `CrawledItem` does it again |
| `imageUrl` | string or null | one image (dba: `images.dbastatic.dk`, tradera: the medium-fit rendition on `img.tradera.net`) |
| `price`, `currency` | number / `DKK`, `SEK` | null price for an auction without an opening bid |
| `saleType` | `FIXED_PRICE`, `AUCTION` | tradera `Auction` / `AuctionBin` are auctions, `ContactOnly` and `PureBin` fixed price |
| `endsAt` | ISO-8601 or null | auction end (tradera: `Sluttid` on the card, exact from the detail pass) |
| `sourceCategory` | string | `Cars/Private Car` (dba `registration_class=1`), `Vehicles/Cars` (tradera category 1001) |
| `attributes` | object | `brand`, `model`, `condition`, `model_year`, `km`, `fuel`, `gearbox`, `seller_type` (dba); `item_type`, `model_year`, `km` (mil x 10), `fuel`, `gearbox` (tradera) |
| `addressRaw` | string or null | dba: the city from the card, `8520 Lystrup` with the detail pass; tradera: none |
| `publishedAt` | ISO-8601 or null | from the relative age on the card (`2 t.`, `Inkom 3 h sedan`), so approximate; exact `startDate` from the tradera detail pass |
| `crawledAt` | ISO-8601 | when the spider produced the line (not stored) |
| `images` | list | dba detail pass only: the full image list (not stored; `imageUrl` is the first) |

The legacy shapes are still read, for the fixtures and the 2024 `dba_cars.json`: `JsonFeedReader` accepts an
indented JSON array as well as JSON lines, and every legacy field is what scrapy's `ItemLoader` emitted, a list
with the page's whitespace.

`DbaFeedParser` (legacy spider `dba_cars` of 2024):

| feed field | becomes |
|---|---|
| `itemUrl` | `url` (canonical) and `external_id` = the `id-<digits>` segment |
| `itemName`, `itemDescription`, `itemImage` | `title`, `brief`, `image_url` |
| `itemPris` | `price` (DKK) |
| `itemCategory` / `itemSubCategory` | `source_category` = `Cars/Private Car` |
| `itemKm`, `itemModelYear` | attributes `km`, `model_year` (digits only: "273.000" -> 273000) |
| `itemAddress` | first element -> `address_raw`, postal code and city; a second element (trade sellers) -> attribute `dealer` |
| `itemPublishedDate` | `published_at` (`yyyy-MM-dd HH:mm:ss.SSSSSS`) |

`TraderaFeedParser` (legacy spider `tradera_cars` of 2024, items from the page's `__NEXT_DATA__`): `itemId` ->
`external_id` and `url` = `https://www.tradera.com/item/{itemId}`; `description` -> `title` and `brief`; `itemType`
containing "auction" -> `sale_type` AUCTION with `ends_at` = `endDate`, else FIXED_PRICE; `startDate` ->
`published_at`; currency SEK; optional `title`, `itemUrl`, `price`, `imageUrl`, `category`, `address`.

### 4a. Quality grade (`listing.domain.ListingQuality`)

"Good candidate" is a grade computed at import from the item's own fields, and recomputed when the liveness check
changes the verdict on the image. The grade and the issue codes behind it are stored (`quality_grade`,
`quality_issues`) and shown by the inventory.

| grade | rule | issue codes |
|---|---|---|
| `REJECT` | a hard field is missing: url, title or image. Stored with its issues, never indexed | `no_url`, `no_title`, `no_image` (plus any soft issue) |
| `WEAK` | every hard field is there but at least one soft issue | `url_pattern` (not the source's canonical item url), `image_not_https`, `image_host_unknown` (not `images.dbastatic.dk`, `billeder.dba.dk`, `img.tradera.net`), `no_price` (fixed price without a price above zero; auctions are exempt), `no_published_at`, `no_brief`, `no_attributes`, `image_dead` (liveness) |
| `GOOD` | no issue at all | |

Only the grades in `announce.listing.index-grades` (default `GOOD,WEAK`) reach the index (`IndexGating`): the
importer indexes a new or changed row when its grade passes and removes the document of a row that was indexed and
no longer passes; the reindex pushes the passing rows only, grades rows that have no grade yet on the way (so one
reindex migrates rows imported before grading existed) and removes the rest. `ImportReport` counts `good`, `weak`
and `reject` next to `inserted` / `updated` / `unchanged` / `rejected` (`rejected` = could not be normalised at all)
and `indexed` = the documents pushed; `indexFailed` counts rows stored whose index call failed after two retries
(logged at ERROR; the next reindex pushes them). The first import after a cold start of the search tier hit the
client's default 1 s time limit once on 2026-10-17, hence the retries and `resilience4j.timelimiter.instances.ocs-indexer`
in the service's configuration.

### 4b. Liveness check (`ListingLivenessService`, `ListingLivenessJob`)

A bounded probe of the ACTIVE and STALE rows, least recently checked first (never-checked rows before all others):
`announce.listing.liveness.batch` rows per run (default 100), sorted by host so one site is hit at a time, with
`announce.listing.liveness.delay` between probes (default 1 s). The probe (`WebClientLinkChecker` behind the
`LinkChecker` port, HEAD with a GET `Range: bytes=0-0` fallback on 405, redirects followed,
`announce.listing.liveness.timeout` 10 s, the bot's user agent) answers OK (2xx/3xx), GONE (404/410), ERROR (any
other status) or UNREACHABLE.

| finding | effect |
|---|---|
| url GONE | a verified removal: row set GONE at once, `url_ok = 0`, `source_status = REMOVED`, document removed through the index writer, `/out/{id}` answers 410 |
| url OK | `url_ok = 1` and nothing else: both sites answer 200 for a sold or ended ad, so a 200 proves nothing (section 4c does) |
| url ERROR / UNREACHABLE | nothing but `url_checked_at` (a blocked or flaky site never empties the index) |
| image OK | `image_ok = 1`; if it was 0 the grade is recomputed (`image_dead` gone) and the row reindexed |
| image GONE / ERROR | `image_ok = 0`, grade recomputed with `image_dead` (GOOD -> WEAK), row reindexed, or its document removed when the grade no longer passes |
| image UNREACHABLE | the old verdict is kept |

`ListingLivenessJob` runs it on `announce.listing.liveness.cron` (default every 15 minutes); disable with
`announce.listing.liveness.enabled=false`. `POST /api/admin/listings/import` of a changed row forgets the image
verdict when the image url changed (the upsert resets `image_ok`), so a new picture is probed afresh.

### 4c. Status feed `listing-status/1` (`ListingStatusExportService`, the status spiders, `ListingStatusService`)

HEAD cannot see "sold", so the question is put to the page itself, by scrapy, the one place that knows the sites'
markup. Three steps, every 6 hours:

1. `ListingStatusExportJob` (`announce.listing.status.cron`, default `0 0 */6 * * *`; `POST
   /api/admin/listings/recheck-export` by hand) writes `<import.dir>/recheck/<source>.urls`: one item url per line,
   the `announce.listing.status.batch` (200) ACTIVE and STALE rows of the source checked longest ago, STALE rows first,
   never-checked rows first. The file is written as `.part` and moved into place.
2. `crawler/run.sh status` runs `dba_status` and `tradera_status` (`announce-recheck.timer`, 30 minutes after the
   export). Each fetches the urls of its list (1.5 s apart, `-a max_items=`, 404 handled as a verdict) and writes
   `<source>_status_<stamp>.jsonl`, one flat object per url:

   ```
   {"schema": "listing-status/1", "source": "DBA", "externalId": "25921343", "url": "https://www.dba.dk/mobility/item/25921343",
    "status": "SOLD", "price": 20000, "currency": "DKK", "endsAt": null, "checkedAt": "2026-10-25T18:00:00Z"}
   ```

   `status` is one of `AVAILABLE`, `SOLD`, `ENDED`, `REMOVED`; `price`, `currency`, `endsAt` are optional refinements.
3. The import flow routes the file (regex `^(dba|tradera)_status_\d{12}\.jsonl$`) to `ListingStatusService.apply`,
   `POST /api/admin/listings/import` does the same by file name. Per line:

   | verdict | effect |
   |---|---|
   | `AVAILABLE` | the row is ACTIVE again (it may have been STALE or GONE), `last_seen_at` = `checkedAt`, a reported price / currency / auction end that differs replaces the row's and recomputes the content hash and grade; the document is (re)indexed when the row was not INDEXED or the price moved |
   | `SOLD`, `ENDED`, `REMOVED` | the row is GONE, its document removed, `/out/{id}` answers 410 |
   | unknown id | counted, ignored |
   | every line | `source_status`, `source_checked_at` recorded; the `StatusReport` answers seen / available / sold / ended / removed / unknown / rejected / reactivated / priceChanged / indexed / documentsRemoved / indexFailed |

The markers the spiders read (surveyed on the live sites on 2026-10-25, fixtures in `crawler/tests/fixtures/*_item_*.html`):

| site | AVAILABLE | SOLD / ENDED | REMOVED |
|---|---|---|---|
| dba.dk | a 200 without the markers; price from the JSON-LD `Product.offers.price` | SOLD: a `w-alert variant="negative"` reading "Denne annonce er ikke længere tilgængelig" / "Varen er blevet solgt eller taget af markedet af sælgeren", or a `w-badge` reading SOLGT above the title. The JSON-LD still says `InStock` on a sold ad, so it is not consulted. "Solgt af <dealer>" is the dealer line of a live ad, not a marker | 404 |
| tradera.com | JSON-LD offer `InStock`; price and `priceCurrency` from it | ENDED: the ending-time paragraph (`class*=endingTime`) reads "Avslutad 23 okt 20:42" (the date becomes `endsAt`) and the offer says `OutOfStock`; SOLD: `OutOfStock` without "Avslutad" (a fixed-price ad, inferred, not surveyed) | an unknown id answers 302 to the category page: a final url off `/item/` (or 404) |

Status runs are not recorded in `listing_import_run` (they would masquerade as the last import); the inventory shows
`sourceStatuses` and `lastSourceCheck` per source instead.

Time zones: the spiders stamp `crawledAt` and `checkedAt` in UTC and the importer stores them as they are
(`FeedFields.dateTime` keeps UTC, as it does for `publishedAt`), while the service's own clock is local; the one-hour
difference is noise for `stale-after` (2 days) and `max-feed-age` (1 day) and is accepted.

## 5. Import path (`listing.application`, `listing.infrastructure.integration`)

`ListingImportService` is transport-agnostic: `importItems(Flux<CrawledItem>)` is the core,
`importFile(source, path)` parses a file through the source's `ListingFeedParser` first. Per item, in feed order:

| item | state of the row | action | counted as |
|---|---|---|---|
| fresh | unknown id | insert, grade, index when the grade passes | `inserted` (+ `good` / `weak` / `reject`) |
| fresh | known, ACTIVE, same content hash | `touchSeen` (`last_seen_at` = the crawl time) | `unchanged` |
| fresh | known, hash differs, or STALE / GONE | overwrite, ACTIVE, regrade, index when the grade passes (document removed when it no longer does) | `updated` (+ grade) |
| old | unknown id | insert as STALE, grade, no index call | `inserted`, `stale` |
| old | known, crawled before the row's last sighting | nothing | `unchanged`, `stale` |
| old | known, crawled after it, hash differs | content and grade taken over, status unchanged, document refreshed or removed accordingly | `updated`, `stale` |
| any | cannot be normalised | logged, skipped | `rejected` |

"Fresh" means the item's `crawledAt` is within `announce.listing.max-feed-age` (default `P1D`) or absent (legacy
feeds). The `ImportReport` answers with these counts plus `indexed` (documents pushed) and `indexFailed` (rows stored
whose index call failed and sit PENDING_INDEX for the reconcile job). A run repeated on the same file touches every
row and indexes nothing; every index call goes through the writer of section 6a.

Transport today is the directory, through a Spring Integration flow (`ListingImportFlow`): a
`FileReadingMessageSource` on `announce.listing.import.dir`, polled every `announce.listing.import.poll`
(default one minute), accept-once, regex `^(dba|tradera)_(status_)?\d{12}\.jsonl$` (a stamped crawl feed or a
stamped status feed; the legacy `dba_cars.json`, which the old `^(dba|tradera)_.*\.jsonl?$` also matched, now lives
in `crawler/tests/fixtures/legacy/`), one file per poll. The handler picks the source from the file prefix, runs the
import (or the status service for a `_status_` file), and a file outbound adapter moves the file to `done/` (or
`failed/` when the import threw, so a broken file is not retried every poll). Disable with
`announce.listing.import.enabled=false`. Kafka is the planned next transport (scrapy producer -> topic
`crawled-listings` -> `PublicEventSubscribers.forTopic` -> `importItems`); the service does not change for it.

Admin triggers (`ListingAdminController`):

```
POST /api/admin/listings/import         {"path": "/home/bimeni/announce_crawled_data/dba_202610172301.jsonl", "source": "DBA"}
                                        # a <source>_status_<stamp>.jsonl path answers the StatusReport of section 4c instead
POST /api/admin/listings/reindex        -> {"removed", "indexed", "failed"}   # section 6a; batches of announce.listing.reindex.batch (500)
POST /api/admin/listings/liveness       -> {"checked", "gone", "imageDead", "imageBack", "reindexed"}   # one batch now
POST /api/admin/listings/reconcile      -> {"pending", "repaired", "failed", "hiddenRemoved"}   # both reconcile passes now
POST /api/admin/listings/recheck-export -> {"DBA": n, "TRADERA": m}   # writes recheck/<source>.urls now
POST /api/admin/listings/purge          {"status": "GONE", "olderThan": "P30D"} -> {"deleted", "skipped"}
GET  /api/admin/listings/inventory      -> {"sources": [{"source": "DBA", "domain": "dba.dk", "active", "stale", "gone",
                                             "grades": {"GOOD", "WEAK", "REJECT", "UNGRADED"}, "missingImage", "deadLink", "checked",
                                             "indexStates": {"NONE", "INDEXED", "PENDING_INDEX", "PENDING_REMOVE"}, "indexable", "indexed", "indexGap",
                                             "sourceStatuses": {"AVAILABLE", "SOLD", "ENDED", "REMOVED", "UNCHECKED"}, "lastSourceCheck",
                                             "lastImport": {"file", "startedAt", "finishedAt", "seen", ... "good", "weak", "reject"}}, ...]}
GET  /api/listings/{id}                 -> the row without quality issues, clicks and index columns (public; the SPA page /listing/{id})
```

`source` is optional when the file name carries the prefix. The admin import does not move the file. The purge
deletes GONE rows whose `last_seen_at` is older than `olderThan` (there is no gone-at column and `update_time` moves
on bookkeeping), each document removed first; a row whose removal failed is kept (`skipped`) so the reconcile job can
still reach its document; any other status answers 400. The inventory is a read-model query only: rows per status
and source, the ACTIVE rows per grade (`UNGRADED` = imported before grading existed), `missingImage` = ACTIVE rows
without an image url or with a dead image, `deadLink` = rows the liveness check set GONE, `checked` = ACTIVE rows
probed at least once, the rows per `index_state`, `indexable` = ACTIVE rows whose grade passes the gating,
`indexed` = rows recorded INDEXED and `indexGap` = their difference (0 when the table and the index agree), the rows
per last status verdict with the newest check time, and the latest `listing_import_run`.

## 6. Index (`docker/cqrs/application.indexer-service.yml`)

Both sub-contexts push to the same `announce_index` through `SearchIndexer` (`OcsSearchIndexer` in mode `ocs`,
`RecordingSearchIndexer` in mode `noop`). A listing document (`ListingDocument`) uses the announce field names so
facets and sorts work across both origins:

| field | listing value |
|---|---|
| `announce_id` | the listing id (`dba-1117479380`) |
| `source` | `dba`, `tradera` (announces: `local`). Result + Facet + Filter, never a default scope |
| `external_url` | the source url, Result only (display the domain; click through `/out/{id}`) |
| `source_category` | the site's path, Result only |
| `kind`, `title`, `description` (= brief), `image_url`, `price`, `currency`, `sale_type`, `ends_epoch` | as for goods; `currency` is now a facet |
| `status` | `PUBLISHED` (only ACTIVE listings are indexed) so one status filter covers all hits |
| `category_ids`, `region_id`, `city`, `postal_code` | when mapped / parsed |
| `created_epoch` | `published_at`, else `first_seen_at` |
| `km`, `model_year`, `dealer`, ... | attributes, dynamic facets like goods attributes |

The dynamic-field negative lookahead lists `source`, `external_url` and `source_category` so they stay fixed fields.

### 6a. Index bookkeeping (`ListingIndexWriter`, `ListingIndexReconcileService`, `ListingIndexReconcileJob`)

Before 2026-10-25 a failed `remove` was logged and forgotten, so the index served rows the table had set GONE. Now
every `index` / `remove` of a crawled listing goes through one writer that brackets the call in the table:
`index_state` is set to `PENDING_INDEX` / `PENDING_REMOVE` before the indexer is called and to `INDEXED` (with
`indexed_at`) / `NONE` once the call succeeded. A failed call is logged and left `PENDING_*`; the writer does not
retry, the reconcile job is the retry. `apply(row)` picks index or remove by the gating (ACTIVE and an indexable
grade), and a remove is skipped when the table already says `NONE`. The importer, the sweep, the liveness check,
the status service, the reindex and the purge all use it, so the table always says what the index may hold and a
drift between the two is a `PENDING_*` row, never a silent one.

`ListingIndexReconcileJob` (`announce.listing.reconcile.enabled`, batch `reconcile.batch` 200):

- every `announce.listing.reconcile.cron` (default 5 minutes) `retryPending`: the `PENDING_INDEX` then the
  `PENDING_REMOVE` rows, least recently touched first, each applied as the row says now (indexed when ACTIVE with an
  indexable grade, removed otherwise); a failure stamps the row and moves it to the end of the queue;
- every `announce.listing.reconcile.daily-cron` (default 04:15) `removeHidden`: the document of every row that may
  not be shown but is still recorded `INDEXED`, which catches what the writer could not have left behind on its own
  (a hand edit, a restored table).

`POST /api/admin/listings/reindex` is the full repair after an index rebuild: pass 1 deletes the documents of every
row that may not be shown and whose state is not a confirmed `NONE` (keyset over the id), pass 2 pushes every ACTIVE
indexable row again (grading rows that predate grading on the way). `GET /api/admin/listings/inventory` shows the
four `index_state` counts, `indexable`, `indexed` and `indexGap` per source.

## 7. Click-out

`GET /out/{id}`: 302 with `Location` = the source url and `click_count + 1` for an ACTIVE or STALE listing (the ad
may well be live); 410 for a GONE one (verified sold, ended or removed); 404 for an unknown id. Problems are RFC 7807
(`ListingExceptionHandler`). The customer SPA no longer sends a search hit straight to `/out/{id}` in a new tab: a
crawled card opens the page `/listing/{id}` (`modules/listing/ListingDetail.tsx`, `GET /api/listings/{id}` through
the edge, public), which shows the snippet, price, attributes, city and source domain with an "Open at dba.dk" button
to `/out/{id}` in a new tab, says when a STALE row was last seen, and for a GONE row says "This ad is no longer
available at its source" (with the reason the status check recorded) and links back to the search of the same
kind and category instead of the raw 410. Keys in the `listing` namespace (`en`, `da`, `sv`).

## 8. Configuration

```yaml
announce:
  search:
    mode: ocs            # noop records in memory (tests, local runs without the search tier)
    index: announce_index
  listing:
    stale-after: P2D          # not seen in a fresh feed for this long -> STALE (out of the index, still clickable)
    max-feed-age: P1D         # a feed item crawled earlier never promotes a row or reaches the index
    import:
      enabled: true
      dir: ${ANNOUNCE_LISTING_IMPORT_DIR:/home/bimeni/announce_crawled_data}
      poll: PT1M
    sweep:
      enabled: true
      cron: "0 30 * * * *"
    reindex:
      batch: 500
    reconcile:                # section 6a
      enabled: true
      cron: "0 */5 * * * *"
      daily-cron: "0 15 4 * * *"
      batch: 200
    status:                   # section 4c: recheck url lists for the status spiders
      enabled: true
      cron: "0 0 */6 * * *"
      batch: 200
    index-grades: GOOD,WEAK   # grades that reach the index; REJECT never does
    liveness:
      enabled: true
      cron: "0 */15 * * * *"
      batch: 100
      delay: PT1S
      timeout: PT10S
      user-agent: "Mozilla/5.0 (compatible; AnnounceBot/0.1; link check)"
```

## 9. Tests

`mvn -pl announce-management -P '!webapp' test`: `ListingImportEndToEndTest` (Testcontainers MySQL with the real
schema, EventSourcingDB for the co-hosted aggregate, `announce.search.mode=noop`, a fake `LinkChecker`) imports the
fixtures (three dba items, two tradera items) twice (five rows, three GOOD and two WEAK, five index calls, then
none, every row INDEXED), reads the inventory for them (index states, `indexGap` 0), changes a price (one reindex),
sweeps a row with an old `last_seen_at` (STALE, document removed, `/out/{id}` still 302), checks `/out/{id}`
(302 / 404), re-imports the STALE row (ACTIVE again), drives the admin endpoints, drops stamped files into a
temporary directory for the polling flow (moved to `done/` and `failed/`) next to a `dba_cars.json` that stays
untouched, imports a v2 fixture whose second item has no image (stored REJECT, one index call, never reindexed),
imports an item crawled before `max-feed-age` (stored STALE, no index call, ACTIVE once a fresh feed shows it), runs
the liveness check with a 410 url (GONE, REMOVED, removed, `/out` 410) and a dead then live image (GOOD -> WEAK ->
GOOD, reindexed each time), makes the fake indexer fail once (the sweep leaves PENDING_REMOVE, the reconcile pass
ends NONE; an import leaves PENDING_INDEX, the pass ends INDEXED; a row hidden by hand loses its document in the
daily pass), writes the recheck lists and applies a `listing-status/1` feed (SOLD -> GONE, removed, 410; AVAILABLE on
the STALE row at a new price -> ACTIVE, re-indexed; the same price again -> nothing), reads `GET /api/listings/{id}`
for a GONE, an ACTIVE and an unknown id, purges a GONE row not seen for 40 days (and refuses ACTIVE), checks that
the table and the index agree at the end, and loads the legacy `crawler/tests/fixtures/legacy/dba_cars.json` (four
of its 54 rows grade REJECT: no image) and the newest real feeds of both spiders when present. Unit tests cover the
parsers (legacy and v2), the quality rules, the address normaliser, the content hash, the document and the lifecycle
rules of the entity. `mvn -pl db-reactive test` covers the mappers, including the liveness, quality, inventory,
import-run, index-state and status-feed statements. `pytest` in `crawler/` covers the spiders offline (section 11),
the status parsers over an available, a sold or ended and a removed item page per site among them.

## 10. Out of scope, for later

Geocoding, image mirroring, jobs and events from crawled sources, nutch as a discovery step feeding start urls to
scrapy, the Kafka transport, admin SPA changes (it still shows the 2026-09 listing stats; the inventory endpoint is
not wired to a screen yet), a Java page parser (verification stays in scrapy).

## 11. Crawler runbook (`crawler/`)

The scrapy project (`announce_crawler`, scrapy 2.13 on Python 3.9) replaced the 2024 spiders on 2026-10-17: both
sites changed their markup (dba.dk moved to the Schibsted platform, tradera.com dropped `__NEXT_DATA__`), the old
`tutorial` project on the Desktop is dead and becomes a symlink to `crawler/` after merge.

Setup and run:

```
cd crawler
python3 -m venv .venv && .venv/bin/pip install -r requirements.txt     # a Python with the bz2 module: the pyenv builds on this host lack it, anaconda's 3.9 works
.venv/bin/python -m pytest                                              # offline, over the fixtures in tests/fixtures
./run.sh                                                                # crawl: both list spiders, 5 list pages each (240 dba + 400 tradera items)
MAX_PAGES=20 DETAIL=1 ./run.sh                                          # deeper, with one item page per listing
./run.sh status                                                         # recheck: both status spiders over recheck/<source>.urls (section 4c)
MAX_ITEMS=50 ./run.sh status                                            # a bounded recheck
ANNOUNCE_LISTING_IMPORT_DIR=/srv/feeds ./run.sh                         # another importer directory
.venv/bin/python -m scrapy crawl dba_cars -a max_pages=2 -a registration_class=1,2 -a detail=1
.venv/bin/python -m scrapy crawl tradera_cars -a max_pages=3 -a max_items=100
```

What the spiders do:

- `dba_cars`: `/mobility/search/car?registration_class=N&page=M` (48 products a page, about 18,800 cars in class 1).
  The JSON-LD `CollectionPage` gives name, url, image, brand, model, price and condition; the HTML card next to it
  gives the attribute line (year, km, fuel, gearbox), the city, the seller type and the relative age. `-a detail=1`
  fetches each item page (1.5 s apart) for the postal code (`Placering`), missing specs, the first registration,
  the image list, and `Opdateret` as a fallback date. Only `registration_class=1` (`Cars/Private Car`) was verified;
  2 and 3 are mapped to the 2024 names "Yellow plate cars" and "Truck and Buses" without checking the site.
- `tradera_cars`: `/category/1001?paging=N` (80 cards a page). Cards: id and type in `data-item-card-id` /
  `data-item-type`, title and link on `a[data-testid=item-card-image]`, image from the `picture` source set, price in
  `[data-testid=price]`, attribute spans (year, mil, fuel, gearbox), `Inkom … sedan` (relative age) or `Sluttid 23 okt
  17:59` (auction end, current or next year). `-a detail=1` reads `startDate`, `endDate` and `itemType` from the escaped
  `itemDetails` of the React server payload; when the payload changes shape the card values stay.
- Politeness (`settings.py`): robots.txt obeyed (both sites allow the list and item pages, checked 2026-10-17), one
  request at a time per site, 1 s between requests plus autothrottle, two retries, user agent
  `Mozilla/5.0 (compatible; AnnounceBot/0.1; +https://github.com/joviste/announce)` with `CRAWLER_CONTACT` appended
  when that variable is set. Both sites served the bot user agent on 2026-10-17.
- `dba_status`, `tradera_status` (`spiders/status_base.py`): read `recheck/<source>.urls` (`-a urls=` for another
  file), fetch each item page 1.5 s apart (`-a max_items=`), 404 handled as a verdict, and emit one
  `listing-status/1` line per url through `StatusItemPipeline`; the parsers are `parse_status` in `parsing/dba.py`
  and `parsing/tradera.py` (markers in section 4c). A missing or empty list is skipped.
- Output: `<prefix>_<stamp>.jsonl.part` in the importer directory while the spider runs (prefix `dba`, `tradera`,
  `dba_status`, `tradera_status`), renamed to `.jsonl` by `run.sh` once it exits, so the polling flow (regex
  `^(dba|tradera)_(status_)?\d{12}\.jsonl$`) never imports a half-written file. A bare `scrapy crawl` leaves the
  `.part` file; rename it yourself. `run.sh` passes its stamp to the spiders (`ANNOUNCE_FEED_STAMP`) and renames
  only the file of the spider that just exited: until 2026-12-29 it renamed every `*.jsonl.part` in the directory,
  so a crawl that finished while a recheck was running published the recheck's half-written feed. A spider that
  fails or writes no feed is reported on stderr and `run.sh` exits 3 after the other spiders have run (the systemd
  unit then shows as failed; the feeds that were written are still published).
- tradera.com bot challenge (found 2026-12-29, in effect since about 2026-11-20): list and item pages answer 200
  with a 3 kB "Client Challenge" document that needs JavaScript. `tradera.is_challenge` recognises it; both tradera
  spiders log an error and stop (`CloseSpider("blocked")`), and `parse_status` gives AVAILABLE only on proof (a
  JSON-LD offer or the ending-time text). Before that the list spider logged "0 cards" and the status spider
  reported every url AVAILABLE. The crawler does not work around the challenge; tradera listings need another
  source (the site's own API, or the operator's permission) before they can be refreshed.
- Caps: `-a max_pages` (default 5), `-a max_items` (default 0 = unlimited), `-a start_page`; no hard-coded item count
  any more.
- Tests (`tests/`): `scrapy.http.HtmlResponse` over trimmed copies of the live pages of 2026-10-17
  (`tests/fixtures/*.html`, 5 cards each plus the detail blocks) check every field, the paging and the caps, and the
  pipeline rules. When a site changes its markup, these fail before the feed silently empties; refresh the fixture from
  the live page and fix the parser in `announce_crawler/parsing/`.

Measured on 2026-10-17 (5 pages each): 239 dba items, 400 tradera items, no item dropped; dba items complete,
tradera auctions carry `Sluttid` instead of `Inkom` so they have no `publishedAt` (WEAK), tradera has no address.

Markup drift seen on 2026-10-25: tradera renamed the attribute spans of its cards from
`...__VOdMwW__attribute` to `VOdMwW_attribute` (one underscore), so a crawl with the 2026-10-17 selector imported
400 tradera rows with an empty brief and no attributes (all WEAK, `no_brief`). The selector now matches both
spellings and excludes the `_divider` spans (`test_card_attributes_survive_the_2026_10_25_class_rename`); the saved
list fixture still carries the old spelling. When tradera rows come in WEAK with `no_brief`, look at the card
classes first.

Scheduling (`crawler/systemd/`, user units): `announce-crawler.timer` runs `run.sh` daily at 05:00 with
`MAX_PAGES=10`, `announce-recheck.timer` runs `run.sh status` every 6 hours at :30 (the service wrote the lists at
:00). Both services run `$ANNOUNCE_CRAWLER_DIR/run.sh`; the default is the main checkout's `crawler/`, and
`~/.config/announce-crawler.env` overrides it (on this machine it points at the `listing-availability` worktree until
the branch is merged; delete the line or the file afterwards). Install:

```
mkdir -p ~/.config/systemd/user && cp crawler/systemd/*.service crawler/systemd/*.timer ~/.config/systemd/user/
systemctl --user daemon-reload && systemctl --user enable --now announce-crawler.timer announce-recheck.timer
loginctl enable-linger $USER                     # the timers fire without an open session
systemctl --user list-timers --all | grep announce
journalctl --user -u announce-crawler.service -n 50
```

The crawler directory needs its `.venv` (see the setup above). `scripts/start-stack.sh` warns when the newest crawl
feed in the importer directory is older than `max-feed-age`, since such a feed is imported STALE and the search page
would stay empty of crawled listings.
