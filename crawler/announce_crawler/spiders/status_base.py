"""Shared shape of the status spiders (`dba_status`, `tradera_status`): read the recheck url list the importer wrote
(`<import.dir>/recheck/<source>.urls`, one item url per line; ListingStatusExportService), fetch each item page
politely (1.5 s between requests, caps as arguments) and emit one `listing-status/1` line per url, 404 included.

Arguments: -a urls=<file> (default the importer's recheck list), -a max_items=0 (unlimited).
"""
import os

import scrapy

from announce_crawler.pipelines import StatusItemPipeline  # noqa: F401  (named in custom_settings below)


class StatusSpider(scrapy.Spider):
    source = None               # "dba" / "tradera", set by the subclass
    parser = None               # parse_status(response, now=None, ...) of the source's parsing module
    custom_settings = {
        "DOWNLOAD_DELAY": 1.5,
        "ITEM_PIPELINES": {"announce_crawler.pipelines.StatusItemPipeline": 300},
    }
    # a deleted ad is a verdict, not an error: the parser sees the 404
    handle_httpstatus_list = [404, 410]

    def __init__(self, urls=None, max_items="0", **kwargs):
        super().__init__(**kwargs)
        self.feed_prefix = f"{self.source}_status"
        import_dir = os.environ.get("ANNOUNCE_LISTING_IMPORT_DIR", os.path.expanduser("~/announce_crawled_data"))
        self.urls_file = urls or os.path.join(import_dir, "recheck", f"{self.source}.urls")
        self.max_items = int(max_items)

    def item_urls(self):
        """The urls of the recheck list, in file order, blank lines and comments skipped; [] when the file is missing."""
        if not os.path.isfile(self.urls_file):
            self.logger.warning("no recheck list at %s: nothing to do (POST /api/admin/listings/recheck-export writes it)", self.urls_file)
            return []
        with open(self.urls_file, encoding="utf-8") as f:
            urls = [line.strip() for line in f if line.strip() and not line.startswith("#")]
        return urls[: self.max_items] if self.max_items else urls

    def requests(self):
        for url in self.item_urls():
            yield scrapy.Request(url, callback=self.parse_item, cb_kwargs={"requested_url": url}, dont_filter=True)

    async def start(self):
        for request in self.requests():
            yield request

    def parse_item(self, response, requested_url):
        yield self.parse_status(response, requested_url)

    def parse_status(self, response, requested_url):
        raise NotImplementedError
