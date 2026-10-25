package org.linlinjava.announce.listing.domain;

/** What the last status check saw on the source page ({@code listing-status/1} feed, or the liveness probe for REMOVED). */
public enum SourceStatus {
    AVAILABLE, SOLD, ENDED, REMOVED;

    /** True when the listing is over at its source: the row becomes GONE. */
    public boolean isGone() {
        return this != AVAILABLE;
    }
}
