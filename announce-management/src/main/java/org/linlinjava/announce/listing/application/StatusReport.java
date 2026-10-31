package org.linlinjava.announce.listing.application;

import org.linlinjava.announce.listing.domain.SourceStatus;

/**
 * What one status feed did: {@code seen} lines, per verdict, {@code unknown} ids without a row, {@code rejected}
 * lines that could not be read, {@code reactivated} rows that were STALE or GONE and are ACTIVE again,
 * {@code priceChanged} rows whose price, currency or auction end moved, {@code indexed} and {@code removed} documents.
 */
public record StatusReport(long seen, long available, long sold, long ended, long removed, long unknown, long rejected,
                           long reactivated, long priceChanged, long indexed, long documentsRemoved, long indexFailed) {

    static final StatusReport EMPTY = new StatusReport(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0);

    StatusReport plus(StatusReport o) {
        return new StatusReport(seen + o.seen, available + o.available, sold + o.sold, ended + o.ended, removed + o.removed,
                unknown + o.unknown, rejected + o.rejected, reactivated + o.reactivated, priceChanged + o.priceChanged,
                indexed + o.indexed, documentsRemoved + o.documentsRemoved, indexFailed + o.indexFailed);
    }

    static StatusReport one(SourceStatus s, boolean reactivated, boolean priceChanged, IndexOutcome index) {
        return new StatusReport(1, s == SourceStatus.AVAILABLE ? 1 : 0, s == SourceStatus.SOLD ? 1 : 0, s == SourceStatus.ENDED ? 1 : 0,
                s == SourceStatus.REMOVED ? 1 : 0, 0, 0, reactivated ? 1 : 0, priceChanged ? 1 : 0,
                index.isIndexed() ? 1 : 0, index == IndexOutcome.REMOVED ? 1 : 0, index.isFailed() ? 1 : 0);
    }

    static StatusReport oneUnknown() {
        return new StatusReport(1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 0, 0);
    }

    static StatusReport oneRejected() {
        return new StatusReport(1, 0, 0, 0, 0, 0, 1, 0, 0, 0, 0, 0);
    }
}
