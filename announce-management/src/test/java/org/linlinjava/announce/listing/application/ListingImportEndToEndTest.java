package org.linlinjava.announce.listing.application;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.linlinjava.announce.cqrs.test.containers.CqrsContainers;
import org.linlinjava.announce.cqrs.test.containers.EventSourcingDbContainer;
import org.linlinjava.announce.goods.AnnounceGoodsManagement;
import org.linlinjava.announce.listing.domain.CrawledListing;
import org.linlinjava.announce.listing.domain.CrawledListingRepository;
import org.linlinjava.announce.listing.domain.IndexState;
import org.linlinjava.announce.listing.domain.LinkChecker;
import org.linlinjava.announce.listing.domain.LinkStatus;
import org.linlinjava.announce.listing.domain.ListingGrade;
import org.linlinjava.announce.listing.domain.ListingQuality;
import org.linlinjava.announce.listing.domain.ListingSource;
import org.linlinjava.announce.listing.domain.ListingStatus;
import org.linlinjava.announce.listing.domain.SourceStatus;
import org.linlinjava.announce.listing.infrastructure.integration.ListingImportFlow;
import org.linlinjava.announce.search.RecordingSearchIndexer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.MountableFile;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * The crawled-listing path with containers only (MySQL loaded with the real schema; EventSourcingDB because the
 * service also hosts the announce aggregate): the fixtures (three dba items, two tradera items) are imported twice,
 * the inventory counts them, a changed price is re-indexed once, a row not seen for {@code stale-after} is STALE, out of
 * the index and still clickable, {@code /out/{id}} redirects or answers 410, the admin endpoints import and reindex, the
 * Spring Integration flow polls a directory, moves each file to {@code done/} or {@code failed/} and ignores the legacy
 * {@code dba_cars.json}, a v2 item without image is stored as REJECT and never indexed, an item from an old feed is
 * stored STALE with no index call, the liveness check (fake {@link LinkChecker}) sets a 410 row GONE and downgrades a
 * dead image, a failed index call leaves PENDING_* and the reconcile pass repairs it, a {@code listing-status/1} feed
 * sets SOLD rows GONE and re-indexes AVAILABLE ones, old GONE rows are purged, the public read answers any status, and
 * the real feeds load when present.
 */
@Testcontainers
@SpringBootTest(classes = {AnnounceGoodsManagement.class, ListingImportEndToEndTest.Fakes.class}, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@DirtiesContext
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class ListingImportEndToEndTest {

    static final String SQL = "../db-reactive/sql/";
    static final Path FIXTURES = Path.of("src/test/resources/listings");
    static final Path CRAWLED_DATA = Path.of(System.getProperty("user.home"), "announce_crawled_data");
    /** The 2024 feed, kept as a fixture of the legacy parser (it used to live in the import directory). */
    static final Path LEGACY_DBA_FEED = Path.of("../crawler/tests/fixtures/legacy/dba_cars.json");
    static final Duration WAIT = Duration.ofSeconds(30);
    static final String AYGO = "dba-1117479380";
    static final String FIAT = "dba-1117478095";
    static final String VOLVO = "tradera-640012345";
    static final String SAAB = "tradera-640012346";
    static final String PEUGEOT = "dba-25925994";
    static final String AMAROK = "dba-20647539";
    static final String OLD_FEED_ITEM = "dba-30000001";
    static final Path IMPORT_DIR = tempDir();
    static final DateTimeFormatter ISO_Z = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss'Z'");

    @Container
    static final EventSourcingDbContainer esdb = CqrsContainers.eventSourcingDb();

    @Container
    static final MySQLContainer<?> mysql = new MySQLContainer<>(CqrsContainers.MYSQL_IMAGE)
            .withDatabaseName("announce_reactive_db").withUsername("announce").withPassword("announce")
            .withCopyFileToContainer(MountableFile.forHostPath(SQL + "announce_table.sql"), "/docker-entrypoint-initdb.d/01_tables.sql")
            .withCopyFileToContainer(MountableFile.forHostPath(SQL + "announce_auction_chat.sql"), "/docker-entrypoint-initdb.d/02_auction_chat.sql")
            .withCopyFileToContainer(MountableFile.forHostPath(SQL + "announce_data_en.sql"), "/docker-entrypoint-initdb.d/03_seed.sql")
            .withStartupTimeout(Duration.ofMinutes(5));

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        CqrsContainers.register(registry, esdb, null, mysql);
        registry.add("spring.r2dbc.mybatis.r2dbc-url", () -> CqrsContainers.r2dbcUrl(mysql));
        registry.add("spring.r2dbc.mybatis.username", mysql::getUsername);
        registry.add("spring.r2dbc.mybatis.password", mysql::getPassword);
        registry.add("announce.listing.import.enabled", () -> "true");
        registry.add("announce.listing.import.dir", IMPORT_DIR::toString);
        registry.add("announce.listing.import.poll", () -> "PT1S");
    }

    /** Stands in for the WebClient probe: every url answers OK unless the test says otherwise. */
    static final class FakeLinkChecker implements LinkChecker {
        final Map<String, LinkStatus> verdicts = new ConcurrentHashMap<>();

        @Override
        public reactor.core.publisher.Mono<LinkStatus> check(String url) {
            return reactor.core.publisher.Mono.just(verdicts.getOrDefault(url, LinkStatus.OK));
        }
    }

    @TestConfiguration
    static class Fakes {
        @Bean
        @Primary
        FakeLinkChecker fakeLinkChecker() {
            return new FakeLinkChecker();
        }
    }

    static Path tempDir() {
        try {
            return Files.createTempDirectory("announce-listings-");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Autowired WebTestClient client;
    @Autowired ListingImportService importer;
    @Autowired ListingSweepService sweep;
    @Autowired ListingLivenessService liveness;
    @Autowired ListingIndexReconcileService reconcile;
    @Autowired ListingStatusExportService statusExport;
    @Autowired FakeLinkChecker links;
    @Autowired CrawledListingRepository listings;
    @Autowired RecordingSearchIndexer indexer;

    private ImportReport importAll(String dbaFile) {
        ImportReport dba = importer.importFile(ListingSource.DBA, FIXTURES.resolve(dbaFile)).block();
        ImportReport tradera = importer.importFile(ListingSource.TRADERA, FIXTURES.resolve("tradera_fixture.jsonl")).block();
        return dba.plus(tradera);
    }

    private static String utcNow(Duration minus) {
        return LocalDateTime.now(ZoneOffset.UTC).minus(minus).withNano(0).format(ISO_Z);
    }

    /** A copy of a v2 fixture whose crawl times are set to now, so the fixture never ages past max-feed-age. */
    private static Path freshCopy(String fixture) throws IOException {
        String text = Files.readString(FIXTURES.resolve(fixture)).replaceAll("\"crawledAt\": \"[^\"]*\"", "\"crawledAt\": \"" + utcNow(Duration.ZERO) + "\"");
        Path copy = Files.createTempFile(IMPORT_DIR.getParent(), "fresh-", ".jsonl");
        Files.writeString(copy, text);
        return copy;
    }

    private static String v2Line(String externalId, String price, String crawledAt) {
        return "{\"schema\": \"crawled-item/2\", \"source\": \"DBA\", \"externalId\": \"" + externalId + "\", \"url\": \"https://www.dba.dk/mobility/item/"
                + externalId + "\", \"title\": \"Skoda Octavia\", \"brief\": \"1.6 TDI Ambition Combi\", \"imageUrl\": \"https://images.dbastatic.dk/dynamic/default/item/"
                + externalId + "/a.jpg\", \"price\": " + price + ", \"currency\": \"DKK\", \"saleType\": \"FIXED_PRICE\", \"sourceCategory\": \"Cars/Private Car\","
                + " \"attributes\": {\"km\": \"180000\", \"model_year\": \"2014\"}, \"addressRaw\": \"8000 Aarhus C\", \"publishedAt\": \"2026-10-20T10:00:00Z\","
                + " \"crawledAt\": \"" + crawledAt + "\"}\n";
    }

    private static String statusLine(String source, String externalId, String status, String price) {
        return "{\"schema\": \"listing-status/1\", \"source\": \"" + source + "\", \"externalId\": \"" + externalId + "\", \"url\": \"https://x/" + externalId
                + "\", \"status\": \"" + status + "\", \"price\": " + price + ", \"currency\": null, \"endsAt\": null, \"checkedAt\": \"" + utcNow(Duration.ZERO) + "\"}\n";
    }

    @Test
    @Order(1)
    void fiveItemsImportedTwiceGiveFiveRowsAndFiveIndexCallsThenNone() {
        indexer.clear();
        ImportReport first = importAll("dba_fixture.json");
        assertThat(first).as("3 dba rows GOOD, 2 tradera rows WEAK (no attributes)").isEqualTo(new ImportReport(5, 5, 0, 0, 0, 0, 3, 2, 0, 5, 0));
        assertThat(indexer.indexed()).hasSize(5);
        Map<String, Object> aygo = indexer.indexed().stream().filter(d -> d.id().equals(AYGO)).findFirst().orElseThrow().data();
        assertThat(aygo).containsEntry("source", "dba").containsEntry("kind", "GOODS").containsEntry("city", "Vamdrup")
                .containsEntry("postal_code", "6580").containsEntry("km", "273000").containsEntry("model_year", "2007")
                .containsEntry("source_category", "Cars/Private Car").containsEntry("external_url", "https://www.dba.dk/toyota-aygo/id-1117479380/")
                .doesNotContainKey("category_ids").doesNotContainKey("region_id");
        Map<String, Object> volvo = indexer.indexed().stream().filter(d -> d.id().equals(VOLVO)).findFirst().orElseThrow().data();
        assertThat(volvo).containsEntry("source", "tradera").containsEntry("sale_type", "AUCTION").containsKey("ends_epoch");

        ImportReport second = importAll("dba_fixture.json");
        assertThat(second).isEqualTo(new ImportReport(5, 0, 0, 5, 0, 0, 0, 0, 0, 0, 0));
        assertThat(indexer.indexed()).as("an unchanged run indexes nothing").hasSize(5);

        CrawledListing row = listings.findById(FIAT).block();
        assertThat(row.attributes()).containsEntry("dealer", "Brdr. Møll A/S");
        assertThat(row.address().city()).isEqualTo("Hjørring");
        assertThat(row.status()).isEqualTo(ListingStatus.ACTIVE);
        assertThat(row.quality().grade()).isEqualTo(ListingGrade.GOOD);
        assertThat(row.indexState()).as("the table records what the index holds").isEqualTo(IndexState.INDEXED);
        assertThat(row.indexedAt()).isNotNull();
        assertThat(listings.findById(VOLVO).block().quality().issues()).containsExactly(ListingQuality.NO_ATTRIBUTES);
    }

    @Test
    @Order(2)
    void theInventoryCountsTheFiveRowFixture() {
        client.get().uri("/api/admin/listings/inventory").exchange().expectStatus().isOk().expectBody()
                .jsonPath("$.sources.length()").isEqualTo(2)
                .jsonPath("$.sources[0].source").isEqualTo("DBA")
                .jsonPath("$.sources[0].domain").isEqualTo("dba.dk")
                .jsonPath("$.sources[0].active").isEqualTo(3)
                .jsonPath("$.sources[0].stale").isEqualTo(0)
                .jsonPath("$.sources[0].gone").isEqualTo(0)
                .jsonPath("$.sources[0].grades.GOOD").isEqualTo(3)
                .jsonPath("$.sources[0].grades.WEAK").isEqualTo(0)
                .jsonPath("$.sources[0].grades.REJECT").isEqualTo(0)
                .jsonPath("$.sources[0].grades.UNGRADED").isEqualTo(0)
                .jsonPath("$.sources[0].missingImage").isEqualTo(0)
                .jsonPath("$.sources[0].deadLink").isEqualTo(0)
                .jsonPath("$.sources[0].checked").isEqualTo(0)
                .jsonPath("$.sources[0].indexStates.INDEXED").isEqualTo(3)
                .jsonPath("$.sources[0].indexStates.NONE").isEqualTo(0)
                .jsonPath("$.sources[0].indexStates.PENDING_INDEX").isEqualTo(0)
                .jsonPath("$.sources[0].indexStates.PENDING_REMOVE").isEqualTo(0)
                .jsonPath("$.sources[0].indexable").isEqualTo(3)
                .jsonPath("$.sources[0].indexed").isEqualTo(3)
                .jsonPath("$.sources[0].indexGap").isEqualTo(0)
                .jsonPath("$.sources[0].sourceStatuses.UNCHECKED").isEqualTo(3)
                .jsonPath("$.sources[0].lastSourceCheck").doesNotExist()
                .jsonPath("$.sources[0].lastImport.file").value(f -> assertThat((String) f).endsWith("dba_fixture.json"))
                .jsonPath("$.sources[0].lastImport.seen").isEqualTo(3)
                .jsonPath("$.sources[0].lastImport.unchanged").isEqualTo(3)
                .jsonPath("$.sources[1].source").isEqualTo("TRADERA")
                .jsonPath("$.sources[1].active").isEqualTo(2)
                .jsonPath("$.sources[1].grades.WEAK").isEqualTo(2)
                .jsonPath("$.sources[1].indexed").isEqualTo(2)
                .jsonPath("$.sources[1].lastImport.seen").isEqualTo(2);
    }

    @Test
    @Order(3)
    void aChangedPriceYieldsOneReindex() {
        indexer.clear();
        ImportReport report = importer.importFile(ListingSource.DBA, FIXTURES.resolve("dba_fixture_price_changed.json")).block();
        assertThat(report).isEqualTo(new ImportReport(3, 0, 1, 2, 0, 0, 1, 0, 0, 1, 0));
        assertThat(indexer.indexed()).hasSize(1);
        assertThat(indexer.indexed().get(0).id()).isEqualTo(AYGO);
        assertThat((BigDecimal) indexer.indexed().get(0).data().get("price")).isEqualByComparingTo("21900");
        assertThat(listings.findById(AYGO).block().price()).isEqualByComparingTo("21900");
    }

    @Test
    @Order(4)
    void aRowNotSeenForStaleAfterIsStaleOutOfTheIndexAndStillClickable() {
        indexer.clear();
        LocalDateTime tooOld = LocalDateTime.now().minus(sweep.staleAfter()).minusDays(1);
        listings.touchSeen(FIAT, tooOld).block();
        assertThat(sweep.sweep(100).block()).isEqualTo(1L);
        CrawledListing fiat = listings.findById(FIAT).block();
        assertThat(fiat.status()).as("not seen is not gone").isEqualTo(ListingStatus.STALE);
        assertThat(fiat.indexState()).isEqualTo(IndexState.NONE);
        assertThat(indexer.removed()).containsExactly(FIAT);
        client.get().uri("/out/" + FIAT).exchange().expectStatus().isFound()
                .expectHeader().location("https://www.dba.dk/fiat-500/id-1117478095/");
        assertThat(sweep.sweep(100).block()).as("a second pass finds nothing").isZero();
    }

    @Test
    @Order(5)
    void clickOutRedirectsActiveAndStaleAndAnswers404ForUnknown() {
        client.get().uri("/out/" + AYGO).exchange().expectStatus().isFound()
                .expectHeader().location("https://www.dba.dk/toyota-aygo/id-1117479380/");
        client.get().uri("/out/" + AYGO).exchange().expectStatus().isFound();
        assertThat(listings.findById(AYGO).block().clickCount()).isEqualTo(2);
        assertThat(listings.findById(FIAT).block().clickCount()).as("the STALE click of the test before was counted").isEqualTo(1);
        client.get().uri("/out/dba-0").exchange().expectStatus().isNotFound();
    }

    @Test
    @Order(6)
    void aStaleListingSeenAgainIsActiveAndIndexedAgain() {
        indexer.clear();
        ImportReport report = importer.importFile(ListingSource.DBA, FIXTURES.resolve("dba_fixture_price_changed.json")).block();
        assertThat(report).isEqualTo(new ImportReport(3, 0, 1, 2, 0, 0, 1, 0, 0, 1, 0));
        assertThat(indexer.indexed()).extracting(RecordingSearchIndexer.Indexed::id).containsExactly(FIAT);
        CrawledListing fiat = listings.findById(FIAT).block();
        assertThat(fiat.status()).isEqualTo(ListingStatus.ACTIVE);
        assertThat(fiat.indexState()).isEqualTo(IndexState.INDEXED);
        assertThat(fiat.clickCount()).isEqualTo(1);
        client.get().uri("/out/" + FIAT).exchange().expectStatus().isFound();
    }

    @Test
    @Order(7)
    void adminEndpointsImportAFileAndReindexEveryActiveRow() {
        indexer.clear();
        client.post().uri("/api/admin/listings/import").contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"path\":\"" + FIXTURES.resolve("tradera_fixture.jsonl").toAbsolutePath() + "\"}").exchange()
                .expectStatus().isOk().expectBody().jsonPath("$.seen").isEqualTo(2).jsonPath("$.unchanged").isEqualTo(2);
        client.post().uri("/api/admin/listings/import").contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"path\":\"/nowhere/dba_x.json\"}").exchange().expectStatus().isBadRequest();
        client.post().uri("/api/admin/listings/reindex").exchange().expectStatus().isOk()
                .expectBody().jsonPath("$.indexed").isEqualTo(5).jsonPath("$.removed").isEqualTo(0).jsonPath("$.failed").isEqualTo(0);
        assertThat(indexer.indexed()).hasSize(5);
    }

    @Test
    @Order(8)
    void thePollingFlowImportsStampedFeedsMovesThemAndIgnoresTheLegacyFile() throws IOException {
        Files.copy(FIXTURES.resolve("dba_flow_fixture.json"), IMPORT_DIR.resolve("dba_202410080001.jsonl"));
        Files.copy(FIXTURES.resolve("tradera_broken.jsonl"), IMPORT_DIR.resolve("tradera_202410080002.jsonl"));
        Files.copy(LEGACY_DBA_FEED, IMPORT_DIR.resolve("dba_cars.json"));
        Files.writeString(IMPORT_DIR.resolve("notes.txt"), "ignored");
        await().atMost(WAIT).untilAsserted(() -> {
            assertThat(IMPORT_DIR.resolve(ListingImportFlow.DONE_DIR).resolve("dba_202410080001.jsonl")).exists();
            assertThat(IMPORT_DIR.resolve(ListingImportFlow.FAILED_DIR).resolve("tradera_202410080002.jsonl")).exists();
        });
        assertThat(IMPORT_DIR.resolve("dba_202410080001.jsonl")).doesNotExist();
        assertThat(IMPORT_DIR.resolve("notes.txt")).exists();
        assertThat(IMPORT_DIR.resolve("dba_cars.json")).as("the legacy file does not match the stamped pattern and stays untouched").exists();
        assertThat(IMPORT_DIR.resolve(ListingImportFlow.DONE_DIR).resolve("dba_cars.json")).doesNotExist();
        assertThat(listings.findById("dba-1117400001").block().title()).startsWith("Ford Ka");
        assertThat(listings.findById("tradera-1").block()).as("the good line before the broken one was imported").isNotNull();
        assertThat(listings.findById("dba-" + "1117479380").block().title()).as("the legacy rows came from the fixtures, not from dba_cars.json").startsWith("Toyota");
    }

    @Test
    @Order(9)
    void aV2ItemWithoutImageIsStoredAsRejectAndNeverIndexed() throws IOException {
        indexer.clear();
        ImportReport report = importer.importFile(ListingSource.DBA, freshCopy("dba_v2_fixture.jsonl")).block();
        assertThat(report).isEqualTo(new ImportReport(2, 2, 0, 0, 0, 0, 1, 0, 1, 1, 0));
        assertThat(indexer.indexed()).extracting(RecordingSearchIndexer.Indexed::id).containsExactly(PEUGEOT);
        assertThat(indexer.removed()).isEmpty();
        CrawledListing amarok = listings.findById(AMAROK).block();
        assertThat(amarok.status()).isEqualTo(ListingStatus.ACTIVE);
        assertThat(amarok.quality().grade()).isEqualTo(ListingGrade.REJECT);
        assertThat(amarok.quality().issues()).containsExactly(ListingQuality.NO_IMAGE);
        assertThat(amarok.address().postalCode()).isEqualTo("8000");
        assertThat(amarok.indexState()).isEqualTo(IndexState.NONE);
        Map<String, Object> peugeot = indexer.indexed().get(0).data();
        assertThat(peugeot).containsEntry("external_url", "https://www.dba.dk/mobility/item/25925994").containsEntry("fuel", "Diesel")
                .containsEntry("city", "Lystrup");

        // a reindex pushes the indexable rows only and never the REJECT row
        indexer.clear();
        client.post().uri("/api/admin/listings/reindex").exchange().expectStatus().isOk();
        assertThat(indexer.indexed()).extracting(RecordingSearchIndexer.Indexed::id).doesNotContain(AMAROK).contains(PEUGEOT);
    }

    @Test
    @Order(10)
    void anItemFromAFeedOlderThanMaxFeedAgeIsStoredStaleWithNoIndexCall() throws IOException {
        indexer.clear();
        Path old = Files.createTempFile(IMPORT_DIR.getParent(), "old-", ".jsonl");
        Files.writeString(old, v2Line("30000001", "95000", utcNow(importer.maxFeedAge().plusDays(2))));
        ImportReport report = importer.importFile(ListingSource.DBA, old).block();
        assertThat(report).isEqualTo(new ImportReport(1, 1, 0, 0, 0, 1, 1, 0, 0, 0, 0));
        assertThat(indexer.indexed()).isEmpty();
        CrawledListing row = listings.findById(OLD_FEED_ITEM).block();
        assertThat(row.status()).as("an old list page proves nothing").isEqualTo(ListingStatus.STALE);
        assertThat(row.indexState()).isEqualTo(IndexState.NONE);
        assertThat(row.lastSeenAt()).as("last_seen_at is the crawl time, not the import time").isBefore(LocalDateTime.now().minus(importer.maxFeedAge()));
        client.get().uri("/out/" + OLD_FEED_ITEM).exchange().expectStatus().isFound();

        // the same old feed again: nothing moves
        assertThat(importer.importFile(ListingSource.DBA, old).block()).isEqualTo(new ImportReport(1, 0, 0, 1, 0, 1, 0, 0, 0, 0, 0));
        // a fresh feed showing it: ACTIVE and indexed
        Path fresh = Files.createTempFile(IMPORT_DIR.getParent(), "fresh-", ".jsonl");
        Files.writeString(fresh, v2Line("30000001", "95000", utcNow(Duration.ZERO)));
        assertThat(importer.importFile(ListingSource.DBA, fresh).block()).isEqualTo(new ImportReport(1, 0, 1, 0, 0, 0, 1, 0, 0, 1, 0));
        assertThat(listings.findById(OLD_FEED_ITEM).block().status()).isEqualTo(ListingStatus.ACTIVE);
        assertThat(indexer.indexed()).extracting(RecordingSearchIndexer.Indexed::id).containsExactly(OLD_FEED_ITEM);
    }

    @Test
    @Order(11)
    void theLivenessCheckSetsA410RowGoneAndDowngradesADeadImage() {
        CrawledListing aygo = listings.findById(AYGO).block();
        CrawledListing peugeot = listings.findById(PEUGEOT).block();
        assertThat(peugeot.quality().grade()).isEqualTo(ListingGrade.GOOD);
        links.verdicts.put(aygo.url(), LinkStatus.GONE);
        links.verdicts.put(peugeot.imageUrl(), LinkStatus.GONE);   // unique to this row (the legacy fixtures share one image)
        indexer.clear();

        LivenessReport report = liveness.check(100).block();
        assertThat(report.gone()).isEqualTo(1);
        assertThat(report.imageDead()).isEqualTo(1);
        CrawledListing gone = listings.findById(AYGO).block();
        assertThat(gone.status()).isEqualTo(ListingStatus.GONE);
        assertThat(gone.urlOk()).isFalse();
        assertThat(gone.sourceStatus()).isEqualTo(SourceStatus.REMOVED);
        assertThat(gone.indexState()).isEqualTo(IndexState.NONE);
        assertThat(indexer.removed()).containsExactly(AYGO);
        client.get().uri("/out/" + AYGO).exchange().expectStatus().isEqualTo(410);

        CrawledListing weak = listings.findById(PEUGEOT).block();
        assertThat(weak.quality().grade()).isEqualTo(ListingGrade.WEAK);
        assertThat(weak.quality().issues()).containsExactly(ListingQuality.IMAGE_DEAD);
        assertThat(weak.imageOk()).isFalse();
        assertThat(weak.urlOk()).isTrue();
        assertThat(weak.urlCheckedAt()).isNotNull();
        assertThat(indexer.indexed()).extracting(RecordingSearchIndexer.Indexed::id).containsExactly(PEUGEOT);
        assertThat(listings.findById(FIAT).block().quality().grade()).as("a live image changes nothing").isEqualTo(ListingGrade.GOOD);

        // the image coming back restores the grade and reindexes once more
        links.verdicts.clear();
        indexer.clear();
        LivenessReport again = liveness.check(100).block();
        assertThat(again.imageBack()).isEqualTo(1);
        assertThat(again.gone()).isZero();
        assertThat(listings.findById(PEUGEOT).block().quality().grade()).isEqualTo(ListingGrade.GOOD);
        assertThat(indexer.indexed()).extracting(RecordingSearchIndexer.Indexed::id).containsExactly(PEUGEOT);

        client.get().uri("/api/admin/listings/inventory").exchange().expectStatus().isOk().expectBody()
                .jsonPath("$.sources[0].deadLink").isEqualTo(1)
                .jsonPath("$.sources[0].gone").isEqualTo(1)
                .jsonPath("$.sources[0].sourceStatuses.REMOVED").isEqualTo(1)
                .jsonPath("$.sources[0].lastSourceCheck").exists()
                .jsonPath("$.sources[0].grades.REJECT").isEqualTo(1)
                .jsonPath("$.sources[0].missingImage").isEqualTo(1)
                .jsonPath("$.sources[0].checked").value(n -> assertThat((Integer) n).isGreaterThanOrEqualTo(3));
        client.post().uri("/api/admin/listings/liveness").exchange().expectStatus().isOk().expectBody().jsonPath("$.checked").exists();
    }

    @Test
    @Order(12)
    void aFailedIndexCallLeavesPendingAndTheReconcilePassRepairsIt() {
        // a remove that fails: the sweep leaves PENDING_REMOVE, the retry ends NONE
        indexer.clear();
        listings.touchSeen(VOLVO, LocalDateTime.now().minus(sweep.staleAfter()).minusDays(1)).block();
        indexer.failNext(1);
        assertThat(sweep.sweep(100).block()).isEqualTo(1L);
        CrawledListing volvo = listings.findById(VOLVO).block();
        assertThat(volvo.status()).isEqualTo(ListingStatus.STALE);
        assertThat(volvo.indexState()).as("the table says the document may still be there").isEqualTo(IndexState.PENDING_REMOVE);
        assertThat(indexer.removed()).isEmpty();
        client.get().uri("/api/admin/listings/inventory").exchange().expectStatus().isOk().expectBody()
                .jsonPath("$.sources[1].indexStates.PENDING_REMOVE").isEqualTo(1);

        ReconcileReport retried = reconcile.retryPending(100).block();
        assertThat(retried.pending()).isEqualTo(1);
        assertThat(retried.repaired()).isEqualTo(1);
        assertThat(retried.failed()).isZero();
        assertThat(listings.findById(VOLVO).block().indexState()).isEqualTo(IndexState.NONE);
        assertThat(indexer.removed()).containsExactly(VOLVO);
        assertThat(reconcile.retryPending(100).block().pending()).as("nothing left").isZero();

        // an index that fails: the import leaves PENDING_INDEX, the retry ends INDEXED
        indexer.clear();
        indexer.failNext(1);
        ImportReport report = importer.importFile(ListingSource.DBA, FIXTURES.resolve("dba_fixture.json")).block();
        assertThat(report.indexFailed()).isEqualTo(1);
        assertThat(report.indexed()).isZero();
        assertThat(listings.findById(AYGO).block().indexState()).isEqualTo(IndexState.PENDING_INDEX);
        ReconcileReport again = reconcile.retryPending(100).block();
        assertThat(again.repaired()).isEqualTo(1);
        assertThat(listings.findById(AYGO).block().indexState()).isEqualTo(IndexState.INDEXED);
        assertThat(indexer.indexed()).extracting(RecordingSearchIndexer.Indexed::id).containsExactly(AYGO);

        // the daily pass: a row hidden by hand but still INDEXED loses its document
        listings.updateStatus(SAAB, ListingStatus.GONE, LocalDateTime.now()).block();
        indexer.clear();
        ReconcileReport hidden = reconcile.removeHidden(100).block();
        assertThat(hidden.hiddenRemoved()).isEqualTo(1);
        assertThat(indexer.removed()).containsExactly(SAAB);
        assertThat(listings.findById(SAAB).block().indexState()).isEqualTo(IndexState.NONE);
        client.post().uri("/api/admin/listings/reconcile").exchange().expectStatus().isOk().expectBody().jsonPath("$.pending").isEqualTo(0);
    }

    @Test
    @Order(13)
    void aStatusFeedSetsSoldRowsGoneAndReindexesAvailableOnes() throws IOException {
        // the export writes the recheck lists: STALE rows first, GONE rows never
        Map<String, Long> exported = client.post().uri("/api/admin/listings/recheck-export").exchange().expectStatus().isOk()
                .expectBody(new org.springframework.core.ParameterizedTypeReference<Map<String, Long>>() { }).returnResult().getResponseBody();
        assertThat(exported).containsKeys("DBA", "TRADERA");
        List<String> traderaUrls = Files.readAllLines(statusExport.directory().resolve("tradera.urls"));
        assertThat(traderaUrls.get(0)).as("the STALE Volvo comes first").contains("640012345");
        assertThat(traderaUrls).as("GONE rows are never rechecked").doesNotContain(listings.findById(SAAB).block().url());
        assertThat(Files.readAllLines(statusExport.directory().resolve("dba.urls"))).contains(listings.findById(FIAT).block().url());

        // a status feed through the admin endpoint: SOLD -> GONE, 410, document removed
        indexer.clear();
        Path feed = Files.createTempFile(IMPORT_DIR.getParent(), "dba_status_202610251200", ".jsonl");
        Path named = feed.resolveSibling("dba_status_202610251200.jsonl");
        Files.move(feed, named, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        Files.writeString(named, statusLine("DBA", "1117478095", "SOLD", "null") + statusLine("DBA", "99999999", "AVAILABLE", "1"));
        client.post().uri("/api/admin/listings/import").contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"path\":\"" + named.toAbsolutePath() + "\"}").exchange().expectStatus().isOk().expectBody()
                .jsonPath("$.seen").isEqualTo(2).jsonPath("$.sold").isEqualTo(1).jsonPath("$.unknown").isEqualTo(1)
                .jsonPath("$.documentsRemoved").isEqualTo(1);
        CrawledListing fiat = listings.findById(FIAT).block();
        assertThat(fiat.status()).isEqualTo(ListingStatus.GONE);
        assertThat(fiat.sourceStatus()).isEqualTo(SourceStatus.SOLD);
        assertThat(fiat.sourceCheckedAt()).isNotNull();
        assertThat(fiat.indexState()).isEqualTo(IndexState.NONE);
        assertThat(indexer.removed()).containsExactly(FIAT);
        client.get().uri("/out/" + FIAT).exchange().expectStatus().isEqualTo(410);
        client.post().uri("/api/admin/listings/recheck-export").exchange().expectStatus().isOk();
        assertThat(Files.readAllLines(statusExport.directory().resolve("dba.urls"))).as("a GONE row leaves the recheck list")
                .doesNotContain(fiat.url());

        // a status feed through the polling flow: AVAILABLE on the STALE Volvo at a new price -> ACTIVE, re-indexed
        indexer.clear();
        Files.writeString(IMPORT_DIR.resolve("tradera_status_202610251201.jsonl"), statusLine("TRADERA", "640012345", "AVAILABLE", "61000"));
        await().atMost(WAIT).untilAsserted(() ->
                assertThat(IMPORT_DIR.resolve(ListingImportFlow.DONE_DIR).resolve("tradera_status_202610251201.jsonl")).exists());
        CrawledListing volvo = listings.findById(VOLVO).block();
        assertThat(volvo.status()).isEqualTo(ListingStatus.ACTIVE);
        assertThat(volvo.price()).isEqualByComparingTo("61000");
        assertThat(volvo.sourceStatus()).isEqualTo(SourceStatus.AVAILABLE);
        assertThat(volvo.indexState()).isEqualTo(IndexState.INDEXED);
        assertThat(volvo.lastSeenAt()).isAfter(LocalDateTime.now().minusHours(3));
        assertThat(indexer.indexed()).extracting(RecordingSearchIndexer.Indexed::id).containsExactly(VOLVO);
        assertThat((BigDecimal) indexer.indexed().get(0).data().get("price")).isEqualByComparingTo("61000");
        client.get().uri("/out/" + VOLVO).exchange().expectStatus().isFound();

        // AVAILABLE again at the same price: nothing to index
        indexer.clear();
        Path same = IMPORT_DIR.getParent().resolve("tradera_status_202610251202.jsonl");
        Files.writeString(same, statusLine("TRADERA", "640012345", "AVAILABLE", "61000"));
        client.post().uri("/api/admin/listings/import").contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"path\":\"" + same.toAbsolutePath() + "\"}").exchange().expectStatus().isOk().expectBody()
                .jsonPath("$.available").isEqualTo(1).jsonPath("$.indexed").isEqualTo(0).jsonPath("$.priceChanged").isEqualTo(0);
        assertThat(indexer.indexed()).isEmpty();
    }

    @Test
    @Order(14)
    void thePublicReadAnswersAnyStatusAndHidesTheBookkeeping() {
        client.get().uri("/api/listings/" + FIAT).exchange().expectStatus().isOk().expectBody()
                .jsonPath("$.id").isEqualTo(FIAT)
                .jsonPath("$.source").isEqualTo("dba")
                .jsonPath("$.domain").isEqualTo("dba.dk")
                .jsonPath("$.status").isEqualTo("GONE")
                .jsonPath("$.sourceStatus").isEqualTo("SOLD")
                .jsonPath("$.title").exists()
                .jsonPath("$.categoryId").hasJsonPath()
                .jsonPath("$.clickCount").doesNotExist()
                .jsonPath("$.qualityIssues").doesNotExist()
                .jsonPath("$.indexState").doesNotExist();
        client.get().uri("/api/listings/" + VOLVO).exchange().expectStatus().isOk().expectBody()
                .jsonPath("$.status").isEqualTo("ACTIVE").jsonPath("$.saleType").isEqualTo("AUCTION").jsonPath("$.currency").isEqualTo("SEK");
        client.get().uri("/api/listings/dba-0").exchange().expectStatus().isNotFound();
    }

    @Test
    @Order(15)
    void oldGoneRowsArePurgedWithTheirDocuments() {
        client.post().uri("/api/admin/listings/purge").contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"status\":\"ACTIVE\",\"olderThan\":\"P30D\"}").exchange().expectStatus().isBadRequest();
        client.post().uri("/api/admin/listings/purge").contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"status\":\"GONE\",\"olderThan\":\"P30D\"}").exchange().expectStatus().isOk()
                .expectBody().jsonPath("$.deleted").isEqualTo(0);
        listings.touchSeen(FIAT, LocalDateTime.now().minusDays(40)).block();
        client.post().uri("/api/admin/listings/purge").contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"status\":\"GONE\",\"olderThan\":\"P30D\"}").exchange().expectStatus().isOk()
                .expectBody().jsonPath("$.deleted").isEqualTo(1).jsonPath("$.skipped").isEqualTo(0);
        assertThat(listings.findById(FIAT).block()).isNull();
        assertThat(listings.findById(AYGO).block()).as("a recent GONE row stays").isNotNull();
        client.get().uri("/api/listings/" + FIAT).exchange().expectStatus().isNotFound();
    }

    @Test
    @Order(16)
    void theTableAndTheIndexAgreeAtTheEnd() {
        client.get().uri("/api/admin/listings/inventory").exchange().expectStatus().isOk().expectBody()
                .jsonPath("$.sources[0].indexGap").isEqualTo(0)
                .jsonPath("$.sources[0].indexStates.PENDING_INDEX").isEqualTo(0)
                .jsonPath("$.sources[0].indexStates.PENDING_REMOVE").isEqualTo(0)
                .jsonPath("$.sources[1].indexGap").isEqualTo(0)
                .jsonPath("$.sources[1].indexStates.PENDING_INDEX").isEqualTo(0)
                .jsonPath("$.sources[1].indexStates.PENDING_REMOVE").isEqualTo(0);
    }

    @Test
    @Order(17)
    void theLegacyDbaFeedStillLoadsWithoutErrors() {
        Assumptions.assumeTrue(Files.isRegularFile(LEGACY_DBA_FEED), "no " + LEGACY_DBA_FEED);
        ImportReport report = importer.importFile(ListingSource.DBA, LEGACY_DBA_FEED).block();
        assertThat(report.rejected()).isZero();
        assertThat(report.seen()).isEqualTo(54);
        assertThat(report.stale()).as("the legacy feed carries no crawl time and counts as fresh").isZero();
        assertThat(report.inserted() + report.updated() + report.unchanged()).isEqualTo(54);
        assertThat(report.reject()).as("four rows of the 2024 feed have no image").isEqualTo(4);
        assertThat(report.good() + report.weak()).isEqualTo(50);
    }

    /** The newest {@code <source>_<stamp>.jsonl} of the repo spiders, in the import directory or its {@code done/}. */
    static Path newestRealFeed(String prefix) throws IOException {
        Path best = null;
        for (Path dir : new Path[]{CRAWLED_DATA, CRAWLED_DATA.resolve(ListingImportFlow.DONE_DIR)}) {
            if (!Files.isDirectory(dir)) {
                continue;
            }
            try (var files = Files.list(dir)) {
                Path candidate = files.filter(f -> f.getFileName().toString().matches(prefix + "_\\d{12}\\.jsonl"))
                        .max(java.util.Comparator.comparing(f -> f.getFileName().toString())).orElse(null);
                if (candidate != null && (best == null || candidate.getFileName().toString().compareTo(best.getFileName().toString()) > 0)) {
                    best = candidate;
                }
            }
        }
        return best;
    }

    @Test
    @Order(18)
    void theRealV2FeedsOfBothSpidersImportWithNoRejectAndMostlyGood() throws IOException {
        Path dba = newestRealFeed("dba");
        Path tradera = newestRealFeed("tradera");
        Assumptions.assumeTrue(dba != null && tradera != null, "no real v2 feeds under " + CRAWLED_DATA);
        for (Path feed : new Path[]{dba, tradera}) {
            ImportReport report = importer.importFile(ListingSource.ofPrefix(feed.getFileName().toString()), feed).block();
            assertThat(report.rejected()).as("%s: nothing rejected", feed).isZero();
            assertThat(report.reject()).as("%s: no REJECT grade", feed).isZero();
            assertThat(report.indexFailed()).isZero();
            assertThat(report.good()).as("%s: at least 90%% GOOD", feed).isGreaterThanOrEqualTo(report.seen() * 9 / 10);
            assertThat(report.inserted() + report.updated() + report.unchanged()).isEqualTo(report.seen());
            if (report.stale() > 0) {
                assertThat(report.stale()).as("%s: a feed older than max-feed-age is stored but not indexed", feed).isEqualTo(report.seen());
                assertThat(report.indexed()).isZero();
            } else {
                assertThat(report.indexed()).isEqualTo(report.seen());
            }
        }
    }
}
