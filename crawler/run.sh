#!/usr/bin/env bash
# Runs the spiders and hands their feeds to the importer directory (announce.listing.import.dir).
#
#   ./run.sh                      # crawl: both list spiders, 5 list pages each (240 dba cars, 400 tradera cars)
#   MAX_PAGES=20 DETAIL=1 ./run.sh
#   ./run.sh status               # recheck: both status spiders over recheck/<source>.urls (written by the service)
#   MAX_ITEMS=50 ./run.sh status
#   ANNOUNCE_LISTING_IMPORT_DIR=/srv/feeds ./run.sh
#
# Each spider writes <prefix>_<stamp>.jsonl.part (prefix dba, tradera, dba_status, tradera_status); the file is renamed
# to .jsonl here, once the spider has exited, so the importer (regex ^(dba|tradera)_(status_)?\d{12}\.jsonl$) never
# reads a half-written feed. The systemd user units in systemd/ run the two modes on a timer.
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
case "$MODE" in
  crawl)
    shift || true
    for spider in dba_cars tradera_cars; do
      "$PYTHON" -m scrapy crawl "$spider" -a max_pages="$MAX_PAGES" -a max_items="$MAX_ITEMS" -a detail="$DETAIL" "$@"
    done
    ;;
  status)
    shift
    for spider in dba_status tradera_status; do
      list="$ANNOUNCE_LISTING_IMPORT_DIR/recheck/${spider%_status}.urls"
      if [ ! -s "$list" ]; then
        echo "recheck: no urls in $list, skipping $spider"
        continue
      fi
      "$PYTHON" -m scrapy crawl "$spider" -a urls="$list" -a max_items="$MAX_ITEMS" "$@"
    done
    ;;
  *)
    echo "usage: $0 [crawl|status] [scrapy crawl options]" >&2
    exit 2
    ;;
esac
shopt -s nullglob
for part in "$ANNOUNCE_LISTING_IMPORT_DIR"/*.jsonl.part; do
  mv "$part" "${part%.part}"
  echo "feed: ${part%.part} ($(wc -l < "${part%.part}") items)"
done
