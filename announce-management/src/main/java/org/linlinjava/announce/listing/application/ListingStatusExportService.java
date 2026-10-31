package org.linlinjava.announce.listing.application;

import org.linlinjava.announce.listing.domain.CrawledListing;
import org.linlinjava.announce.listing.domain.CrawledListingRepository;
import org.linlinjava.announce.listing.domain.ListingSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Hands the status spiders their work: {@code <import.dir>/recheck/<source>.urls}, one item url per line, the
 * {@code announce.listing.status.batch} ACTIVE and STALE rows of the source checked longest ago (STALE first,
 * never-checked first). The file is written next to its final name and moved into place, so a spider never reads a
 * half-written list. The spiders answer with a {@code <source>_status_<stamp>.jsonl} feed that the import flow routes
 * to {@link ListingStatusService}.
 */
@Service
public class ListingStatusExportService {

    private static final Logger log = LoggerFactory.getLogger(ListingStatusExportService.class);
    public static final String RECHECK_DIR = "recheck";

    private final CrawledListingRepository listings;
    private final Path dir;
    private final int batch;

    public ListingStatusExportService(CrawledListingRepository listings,
                                      @Value("${announce.listing.import.dir:/home/bimeni/announce_crawled_data}") String dir,
                                      @Value("${announce.listing.status.batch:200}") int batch) {
        this.listings = listings;
        this.dir = Path.of(dir, RECHECK_DIR);
        this.batch = batch;
    }

    public Path directory() {
        return dir;
    }

    /** Writes one url file per source; answers the number of urls per source. */
    public Mono<Map<ListingSource, Long>> export() {
        return Flux.fromArray(ListingSource.values())
                .concatMap(source -> listings.forStatusCheck(source, batch).map(CrawledListing::url).collectList()
                        .publishOn(Schedulers.boundedElastic())
                        .map(urls -> {
                            write(source, urls);
                            return Map.entry(source, (long) urls.size());
                        }))
                .collectMap(Map.Entry::getKey, Map.Entry::getValue, () -> new LinkedHashMap<ListingSource, Long>())
                .doOnNext(m -> log.info("status recheck lists written to {}: {}", dir, m));
    }

    private void write(ListingSource source, List<String> urls) {
        try {
            Files.createDirectories(dir);
            Path target = dir.resolve(source.facetValue() + ".urls");
            Path part = dir.resolve(source.facetValue() + ".urls.part");
            Files.write(part, urls, StandardCharsets.UTF_8);
            Files.move(part, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
