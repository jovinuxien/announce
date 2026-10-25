package org.linlinjava.announce.listing.application;

/**
 * What one reconcile pass did: PENDING_* rows retried, of which {@code repaired} ended INDEXED or NONE and
 * {@code failed} stayed pending; {@code hiddenRemoved} documents deleted for rows that may not be shown but were still INDEXED.
 */
public record ReconcileReport(long pending, long repaired, long failed, long hiddenRemoved) {

    static final ReconcileReport EMPTY = new ReconcileReport(0, 0, 0, 0);

    ReconcileReport plusPending(IndexOutcome o) {
        return new ReconcileReport(pending + 1, repaired + (o.isFailed() ? 0 : 1), failed + (o.isFailed() ? 1 : 0), hiddenRemoved);
    }

    ReconcileReport plusHidden(IndexOutcome o) {
        return new ReconcileReport(pending, repaired, failed + (o.isFailed() ? 1 : 0), hiddenRemoved + (o == IndexOutcome.REMOVED ? 1 : 0));
    }

    ReconcileReport plus(ReconcileReport o) {
        return new ReconcileReport(pending + o.pending, repaired + o.repaired, failed + o.failed, hiddenRemoved + o.hiddenRemoved);
    }
}
