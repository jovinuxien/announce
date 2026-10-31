package org.linlinjava.announce.listing.interfaces.rest;

import org.linlinjava.announce.listing.application.ImportReport;
import org.linlinjava.announce.listing.application.ListingImportService;
import org.linlinjava.announce.listing.application.ListingIndexReconcileService;
import org.linlinjava.announce.listing.application.ListingInventory;
import org.linlinjava.announce.listing.application.ListingInventoryService;
import org.linlinjava.announce.listing.application.ListingLivenessService;
import org.linlinjava.announce.listing.application.ListingPurgeService;
import org.linlinjava.announce.listing.application.ListingReindexService;
import org.linlinjava.announce.listing.application.ListingStatusExportService;
import org.linlinjava.announce.listing.application.ListingStatusService;
import org.linlinjava.announce.listing.application.LivenessReport;
import org.linlinjava.announce.listing.application.PurgeReport;
import org.linlinjava.announce.listing.application.ReconcileReport;
import org.linlinjava.announce.listing.application.ReindexReport;
import org.linlinjava.announce.listing.application.StatusReport;
import org.linlinjava.announce.listing.domain.ListingSource;
import org.linlinjava.announce.listing.domain.ListingStatus;
import org.linlinjava.announce.listing.infrastructure.integration.ListingImportFlow;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;

/**
 * Admin triggers for the crawled listings: import one feed file by path (a crawl feed or a status feed, the source
 * taken from the body or, when absent, from the file name prefix), a full reindex after an index rebuild, one liveness
 * batch now, an index reconcile pass now, the recheck url lists for the status spiders now, a purge of old GONE rows,
 * and the inventory (counts per source, status, grade, index state and source status, last import).
 */
@RestController
@RequestMapping("/api/admin/listings")
public class ListingAdminController {

    /** {@code {"path": "/.../dba_202410081230.jsonl", "source": "DBA"}}; source optional. */
    public record ImportRequest(String path, ListingSource source) {
    }

    /** {@code {"status": "GONE", "olderThan": "P30D"}}; only GONE is accepted. */
    public record PurgeRequest(ListingStatus status, Duration olderThan) {
    }

    private final ListingImportService importer;
    private final ListingStatusService status;
    private final ListingReindexService reindex;
    private final ListingLivenessService liveness;
    private final ListingIndexReconcileService reconcile;
    private final ListingStatusExportService statusExport;
    private final ListingPurgeService purge;
    private final ListingInventoryService inventory;

    public ListingAdminController(ListingImportService importer, ListingStatusService status, ListingReindexService reindex,
                                  ListingLivenessService liveness, ListingIndexReconcileService reconcile,
                                  ListingStatusExportService statusExport, ListingPurgeService purge, ListingInventoryService inventory) {
        this.importer = importer;
        this.status = status;
        this.reindex = reindex;
        this.liveness = liveness;
        this.reconcile = reconcile;
        this.statusExport = statusExport;
        this.purge = purge;
        this.inventory = inventory;
    }

    /** A crawl feed answers an {@link ImportReport}, a {@code <source>_status_<stamp>.jsonl} feed a {@link StatusReport}. */
    @PostMapping("/import")
    public Mono<Object> importFile(@RequestBody ImportRequest request) {
        if (request.path() == null || request.path().isBlank()) {
            throw new IllegalArgumentException("path is required");
        }
        Path file = Path.of(request.path());
        if (!Files.isRegularFile(file)) {
            throw new IllegalArgumentException("not a readable file: " + file);
        }
        String name = file.getFileName().toString();
        ListingSource source = request.source() != null ? request.source() : ListingSource.ofPrefix(name);
        return ListingImportFlow.STATUS_FILE.matcher(name).matches()
                ? status.applyFile(source, file).cast(Object.class)
                : importer.importFile(source, file).cast(Object.class);
    }

    @PostMapping("/reindex")
    public Mono<ReindexReport> reindex() {
        return reindex.reindex();
    }

    /** One liveness batch now (same bounds as the scheduled job). */
    @PostMapping("/liveness")
    public Mono<LivenessReport> checkLiveness() {
        return liveness.check();
    }

    /** Retries the PENDING_* rows and removes the documents of hidden rows now. */
    @PostMapping("/reconcile")
    public Mono<ReconcileReport> reconcile() {
        return reconcile.reconcileAll();
    }

    /** Writes {@code recheck/<source>.urls} for the status spiders now; answers the number of urls per source. */
    @PostMapping("/recheck-export")
    public Mono<Map<ListingSource, Long>> exportRecheckLists() {
        return statusExport.export();
    }

    @PostMapping("/purge")
    public Mono<PurgeReport> purge(@RequestBody PurgeRequest request) {
        if (request.status() == null || request.olderThan() == null) {
            throw new IllegalArgumentException("status and olderThan are required");
        }
        return purge.purge(request.status(), request.olderThan());
    }

    @GetMapping("/inventory")
    public Mono<ListingInventory> inventory() {
        return inventory.inventory();
    }
}
