package org.linlinjava.announce.listing.infrastructure.persistence.mybatis;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.linlinjava.announce.db.dao.reactive.CrawledListingMapper;
import org.linlinjava.announce.db.domain.CrawledListingExample;
import org.linlinjava.announce.listing.domain.CrawledListing;
import org.linlinjava.announce.listing.domain.CrawledListingRepository;
import org.linlinjava.announce.listing.domain.IndexState;
import org.linlinjava.announce.listing.domain.InventoryCount;
import org.linlinjava.announce.listing.domain.ListingGrade;
import org.linlinjava.announce.listing.domain.ListingQuality;
import org.linlinjava.announce.listing.domain.ListingSource;
import org.linlinjava.announce.listing.domain.ListingStatus;
import org.linlinjava.announce.listing.domain.SourceStatus;
import org.springframework.stereotype.Repository;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** {@link CrawledListingRepository} over the {@code crawled_listing} mapper of db-reactive. */
@Repository
public class MyBatisCrawledListingRepository implements CrawledListingRepository {

    private final CrawledListingMapper mapper;
    private final ListingRows rows;
    private final Clock clock;

    public MyBatisCrawledListingRepository(CrawledListingMapper mapper, ObjectMapper json, Clock clock) {
        this.mapper = mapper;
        this.rows = new ListingRows(json);
        this.clock = clock;
    }

    @Override
    public Mono<CrawledListing> findById(String id) {
        return mapper.selectByPrimaryKey(id).map(rows::toDomain);
    }

    @Override
    public Mono<Void> save(CrawledListing listing) {
        return mapper.upsert(rows.toRow(listing, LocalDateTime.now(clock))).then();
    }

    @Override
    public Mono<Void> touchSeen(String id, LocalDateTime seenAt) {
        return mapper.touchSeen(id, seenAt).then();
    }

    @Override
    public Mono<Void> updateStatus(String id, ListingStatus status, LocalDateTime now) {
        return mapper.updateStatus(id, status.name(), now).then();
    }

    @Override
    public Flux<String> staleIds(LocalDateTime before, int limit) {
        return mapper.selectStaleIds(before, limit);
    }

    @Override
    public Flux<CrawledListing> activePage(long offset, int limit) {
        CrawledListingExample example = new CrawledListingExample();
        example.or().andStatusEqualTo(ListingStatus.ACTIVE.name());
        example.setOrderByClause("id asc");
        return mapper.selectPageByExample(example, offset, limit).map(rows::toDomain);
    }

    @Override
    public Mono<CrawledListing> recordClick(String id, LocalDateTime now) {
        return mapper.incrementClickCount(id, now).filter(n -> n > 0).flatMap(n -> findById(id));
    }

    @Override
    public Flux<CrawledListing> forLivenessCheck(int limit) {
        return mapper.selectForLivenessCheck(limit).map(rows::toDomain);
    }

    @Override
    public Mono<Void> updateLiveness(String id, LocalDateTime checkedAt, Boolean urlOk, Boolean imageOk) {
        return mapper.updateLiveness(id, checkedAt, urlOk, imageOk).then();
    }

    @Override
    public Mono<Void> updateQuality(String id, ListingQuality quality, LocalDateTime now) {
        return mapper.updateQuality(id, quality.grade().name(), rows.issues(quality), now).then();
    }

    @Override
    public Mono<Void> markIndexState(String id, IndexState state, LocalDateTime now) {
        return (state == IndexState.INDEXED ? mapper.markIndexed(id, now) : mapper.markIndexState(id, state.name(), now)).then();
    }

    @Override
    public Flux<CrawledListing> byIndexState(IndexState state, int limit) {
        return mapper.selectByIndexState(state.name(), limit).map(rows::toDomain);
    }

    @Override
    public Flux<CrawledListing> hiddenWithDocument(Set<ListingGrade> grades, Set<IndexState> states, String afterId, int limit) {
        if (states.isEmpty()) {
            return Flux.empty();
        }
        // an empty grade set would make the SQL "not in ()" invalid: a grade no row can hold keeps every row "hidden"
        List<String> gradeNames = grades.isEmpty() ? List.of("-") : grades.stream().map(Enum::name).toList();
        return mapper.selectHiddenWithDocument(gradeNames, states.stream().map(Enum::name).toList(), afterId == null ? "" : afterId, limit)
                .map(rows::toDomain);
    }

    @Override
    public Flux<CrawledListing> forStatusCheck(ListingSource source, int limit) {
        return mapper.selectForStatusCheck(source.name(), limit).map(rows::toDomain);
    }

    @Override
    public Mono<Void> updateSourceStatus(String id, SourceStatus status, LocalDateTime checkedAt) {
        return mapper.updateSourceStatus(id, status.name(), checkedAt).then();
    }

    @Override
    public Flux<CrawledListing> goneNotSeenSince(LocalDateTime before, int limit) {
        CrawledListingExample example = new CrawledListingExample();
        example.or().andStatusEqualTo(ListingStatus.GONE.name()).andLastSeenAtLessThan(before);
        example.setOrderByClause("id asc");
        return mapper.selectPageByExample(example, 0, limit).map(rows::toDomain);
    }

    @Override
    public Mono<Void> delete(String id) {
        return mapper.deleteByPrimaryKey(id).then();
    }

    @Override
    public Flux<InventoryCount> inventoryCounts() {
        return mapper.selectInventoryCounts().map(MyBatisCrawledListingRepository::toCount);
    }

    private static InventoryCount toCount(Map<String, Object> m) {
        Object grade = m.get("quality_grade");
        Object indexState = m.get("index_state");
        Object sourceStatus = m.get("source_status");
        Object lastCheck = m.get("last_source_check");
        return new InventoryCount(ListingSource.valueOf((String) m.get("source")), ListingStatus.valueOf((String) m.get("status")),
                grade == null ? null : ListingGrade.valueOf((String) grade),
                indexState == null ? IndexState.NONE : IndexState.valueOf((String) indexState),
                sourceStatus == null ? null : SourceStatus.valueOf((String) sourceStatus),
                number(m.get("total")), number(m.get("missing_image")), number(m.get("dead_link")), number(m.get("checked")),
                lastCheck instanceof LocalDateTime t ? t : null);
    }

    private static long number(Object o) {
        return o == null ? 0 : ((Number) o).longValue();
    }
}
