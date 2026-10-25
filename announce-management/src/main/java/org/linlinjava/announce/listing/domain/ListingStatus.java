package org.linlinjava.announce.listing.domain;

/**
 * ACTIVE while a fresh feed keeps showing the listing; STALE once no feed has shown it for
 * {@code announce.listing.stale-after} (the ad may well be live, so it stays clickable but leaves the index);
 * GONE only after a verification: a status spider saw it sold, ended or removed, or the source url answers 404/410.
 */
public enum ListingStatus {
    ACTIVE, STALE, GONE
}
