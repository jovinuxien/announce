-- listing-availability (2026-10-25): STALE status, index bookkeeping and source status on crawled_listing.
-- Upgrade of a live announce_reactive_db built before this date; announce_table.sql already carries the columns.
--   mysql -uannounce -p announce_reactive_db < db-reactive/sql/migrations/2026-10-25_listing_availability.sql
ALTER TABLE `crawled_listing`
  MODIFY `status` varchar(20) NOT NULL DEFAULT 'ACTIVE' COMMENT 'ACTIVE (seen in a fresh feed), STALE (not seen for stale-after; the ad may well be live), GONE (verified sold, ended or removed)',
  ADD COLUMN `index_state` varchar(16) NOT NULL DEFAULT 'NONE' COMMENT 'what the search index holds for this row: NONE, INDEXED, PENDING_INDEX, PENDING_REMOVE (ListingIndexWriter; ListingIndexReconcileJob retries PENDING_*)' AFTER `image_ok`,
  ADD COLUMN `indexed_at` datetime DEFAULT NULL COMMENT 'last successful index call' AFTER `index_state`,
  ADD COLUMN `source_status` varchar(16) DEFAULT NULL COMMENT 'what the last status check saw on the source page: AVAILABLE, SOLD, ENDED, REMOVED (listing-status/1 feed, or the liveness probe for REMOVED)' AFTER `indexed_at`,
  ADD COLUMN `source_checked_at` datetime DEFAULT NULL COMMENT 'time of that status check' AFTER `source_status`,
  ADD KEY `idx_crawled_listing_index_state` (`index_state`),
  ADD KEY `idx_crawled_listing_status_source_checked` (`status`, `source_checked_at`);
-- Rows the liveness probe already found dead (404/410) are the verified removals of the old scheme.
UPDATE `crawled_listing` SET `source_status` = 'REMOVED', `source_checked_at` = `url_checked_at` WHERE `status` = 'GONE' AND `url_ok` = 0;
-- Every other GONE row was set GONE on age alone: the ad may well be live, so it becomes STALE and the status spiders settle it.
UPDATE `crawled_listing` SET `status` = 'STALE' WHERE `status` = 'GONE' AND (`url_ok` IS NULL OR `url_ok` = 1);
-- Before the bookkeeping existed every row's document was pushed and removals were sometimes lost, so a row that is
-- not ACTIVE may still have a document: record INDEXED for them, and POST /api/admin/listings/reindex (pass 1) or the
-- daily reconcile pass removes those documents. ACTIVE rows are re-pushed by the next feed or the reindex (pass 2).
UPDATE `crawled_listing` SET `index_state` = 'INDEXED' WHERE `index_state` = 'NONE' AND `status` <> 'ACTIVE';
