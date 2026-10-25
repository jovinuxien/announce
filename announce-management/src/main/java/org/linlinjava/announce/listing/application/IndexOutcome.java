package org.linlinjava.announce.listing.application;

/** What one pass of {@link ListingIndexWriter} did to a row's document. */
public enum IndexOutcome {
    /** The document was pushed and the row is INDEXED. */
    INDEXED,
    /** The document was deleted and the row is NONE. */
    REMOVED,
    /** Nothing to do: the row may not be shown and holds no document. */
    SKIPPED,
    /** The index call failed; the row is left PENDING_INDEX or PENDING_REMOVE for the reconcile job. */
    FAILED;

    public boolean isIndexed() {
        return this == INDEXED;
    }

    public boolean isFailed() {
        return this == FAILED;
    }
}
