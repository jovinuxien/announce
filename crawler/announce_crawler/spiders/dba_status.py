"""dba.dk status recheck: one item page per url of recheck/dba.urls -> listing-status/1 (see status_base)."""
from announce_crawler.parsing import dba
from announce_crawler.spiders.status_base import StatusSpider


class DbaStatusSpider(StatusSpider):
    name = "dba_status"
    source = "dba"
    allowed_domains = ["www.dba.dk"]

    def parse_status(self, response, requested_url):
        line = dba.parse_status(response)
        line["url"] = requested_url.split("?", 1)[0]
        return line
