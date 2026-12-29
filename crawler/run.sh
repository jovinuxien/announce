#!/usr/bin/env bash
# Runs the spiders and hands their feeds to the importer directory (announce.listing.import.dir).
#
#   ./run.sh                      # crawl: both list spiders, 5 list pages each (240 dba cars, 400 tradera cars)
#   MAX_PAGES=20 DETAIL=1 ./run.sh
#   ./run.sh status               # recheck: both status spiders over recheck/<source>.urls (written by the service)
#   MAX_ITEMS=50 ./run.sh status
#   ANNOUNCE_LISTING_IMPORT_DIR=/srv/feeds ./run.sh
#
# Each spider writes <prefix>_<stamp>.jsonl.part (prefix dba, tradera, dba_status, tradera_status) with the stamp of
# this run (ANNOUNCE_FEED_STAMP); that one file is renamed to .jsonl here once its spider has exited, so the importer
# (regex ^(dba|tradera)_(status_)?\d{12}\.jsonl$) never reads a half-written feed, and a crawl and a recheck running
# at the same time never rename each other's file. A spider that fails or writes no feed (site blocked, markup
# change) is reported and the script exits 3 after the other spiders have run, so the systemd unit shows as failed.
# The systemd user units in systemd/ run the two modes on a timer.
set -euo pipefail
cd "$(dirname "$0")"
export ANNOUNCE_LISTING_IMPORT_DIR="${ANNOUNCE_LISTING_IMPORT_DIR:-$HOME/announce_crawled_data}"
MODE="${1:-crawl}"
MAX_PAGES="${MAX_PAGES:-5}"
MAX_ITEMS="${MAX_ITEMS:-0}"
DETAIL="${DETAIL:-0}"
PYTHON="${PYTHON:-.venv/bin/python}"
if [ ! -x "$PYTHON" ]; then
  echo "no venv: python3 -m venv .venv && .venv/bin/pip install -r requirements.txt (a Python with the bz2 module)" >&2
  exit 1
fi
mkdir -p "$ANNOUNCE_LISTING_IMPORT_DIR"
export ANNOUNCE_FEED_STAMP="${ANNOUNCE_FEED_STAMP:-$(date +%Y%m%d%H%M)}"
failed=0

# run_spider <feed prefix> <spider> [scrapy crawl options]: runs it, then publishes the feed this run wrote for it.
run_spider() {
  local prefix="$1" spider="$2"
  shift 2
  local part="$ANNOUNCE_LISTING_IMPORT_DIR/${prefix}_${ANNOUNCE_FEED_STAMP}.jsonl.part"
  if ! "$PYTHON" -m scrapy crawl "$spider" "$@"; then
    echo "error: $spider failed; ${part##*/} (if any) is left unpublished" >&2
    failed=1
  elif [ -s "$part" ]; then
    mv "$part" "${part%.part}"
    echo "feed: ${part%.part} ($(wc -l < "${part%.part}") items)"
  else
    rm -f "$part"
    echo "error: $spider wrote no feed (site blocked or markup change, see its log above)" >&2
    failed=1
  fi
}

case "$MODE" in
  crawl)
    shift || true
    run_spider dba dba_cars -a max_pages="$MAX_PAGES" -a max_items="$MAX_ITEMS" -a detail="$DETAIL" "$@"
    run_spider tradera tradera_cars -a max_pages="$MAX_PAGES" -a max_items="$MAX_ITEMS" -a detail="$DETAIL" "$@"
    ;;
  status)
    shift
    for source in dba tradera; do
      list="$ANNOUNCE_LISTING_IMPORT_DIR/recheck/$source.urls"
      if [ ! -s "$list" ]; then
        echo "recheck: no urls in $list, skipping ${source}_status"
        continue
      fi
      run_spider "${source}_status" "${source}_status" -a urls="$list" -a max_items="$MAX_ITEMS" "$@"
    done
    ;;
  *)
    echo "usage: $0 [crawl|status] [scrapy crawl options]" >&2
    exit 2
    ;;
esac
[ "$failed" -eq 0 ] || exit 3
