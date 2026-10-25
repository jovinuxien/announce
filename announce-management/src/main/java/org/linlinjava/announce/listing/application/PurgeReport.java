package org.linlinjava.announce.listing.application;

/** What a purge did: rows deleted (their documents removed first) and rows kept because the document removal failed. */
public record PurgeReport(long deleted, long skipped) {

    static final PurgeReport EMPTY = new PurgeReport(0, 0);

    PurgeReport plus(PurgeReport o) {
        return new PurgeReport(deleted + o.deleted, skipped + o.skipped);
    }
}
