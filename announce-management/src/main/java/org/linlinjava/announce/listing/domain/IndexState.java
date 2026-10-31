package org.linlinjava.announce.listing.domain;

/**
 * What the search index holds for a row, as the table records it: NONE (no document), INDEXED (document present),
 * PENDING_INDEX / PENDING_REMOVE (a call was started and has not been confirmed; the reconcile job retries it).
 */
public enum IndexState {
    NONE, INDEXED, PENDING_INDEX, PENDING_REMOVE;

    /** True when a document may be in the index (anything but a confirmed NONE). */
    public boolean mayHoldDocument() {
        return this != NONE;
    }
}
