"""tradera.com status recheck: one item page per url of recheck/tradera.urls -> listing-status/1 (see status_base).
An unknown id is answered with a redirect to the category page; the parser reads that as REMOVED."""
from announce_crawler.parsing import tradera
from announce_crawler.spiders.status_base import StatusSpider


class TraderaStatusSpider(StatusSpider):
    name = "tradera_status"
    source = "tradera"
    allowed_domains = ["www.tradera.com"]

    def parse_status(self, response, requested_url):
        return tradera.parse_status(response, requested_url=requested_url)
