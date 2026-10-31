package org.linlinjava.announce.listing.application;

/** What a full reindex did: documents deleted for rows that may not be shown, documents pushed for the rest, failures left PENDING_*. */
public record ReindexReport(long removed, long indexed, long failed) {

    static final ReindexReport EMPTY = new ReindexReport(0, 0, 0);

    ReindexReport plus(IndexOutcome o) {
        return switch (o) {
            case INDEXED -> new ReindexReport(removed, indexed + 1, failed);
            case REMOVED -> new ReindexReport(removed + 1, indexed, failed);
            case FAILED -> new ReindexReport(removed, indexed, failed + 1);
            case SKIPPED -> this;
        };
    }

    ReindexReport plus(ReindexReport o) {
        return new ReindexReport(removed + o.removed, indexed + o.indexed, failed + o.failed);
    }
}
