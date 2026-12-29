"""The status spiders over trimmed item pages saved on 2026-10-25: a change of the sold/ended markers fails here first."""
from datetime import datetime, timezone

from scrapy.http import HtmlResponse

from announce_crawler.parsing import dba, tradera
from announce_crawler.pipelines import StatusItemPipeline
from announce_crawler.spiders.dba_status import DbaStatusSpider
from announce_crawler.spiders.tradera_status import TraderaStatusSpider
from tests.conftest import FIXTURES, response

NOW = datetime(2026, 10, 25, 18, 0, tzinfo=timezone.utc)


def status_response(name, url, status=200):
    return HtmlResponse(url=url, status=status, body=(FIXTURES / name).read_bytes(), encoding="utf-8")


def test_dba_available_ad_gives_available_with_the_price():
    line = dba.parse_status(status_response("dba_item_available.html", "https://www.dba.dk/mobility/item/25929481"))
    assert line["schema"] == "listing-status/1"
    assert line["source"] == "DBA"
    assert line["externalId"] == "25929481"
    assert line["url"] == "https://www.dba.dk/mobility/item/25929481"
    assert line["status"] == "AVAILABLE"
    assert line["price"] == 26000
    assert line["currency"] == "DKK"
    assert line["endsAt"] is None


def test_dba_sold_ad_is_sold_despite_in_stock_json_ld():
    line = dba.parse_status(status_response("dba_item_sold.html", "https://www.dba.dk/mobility/item/25921343"))
    assert line["status"] == "SOLD"
    assert line["externalId"] == "25921343"
    assert line["price"] == 20000


def test_dba_404_is_removed():
    line = dba.parse_status(status_response("dba_item_removed.html", "https://www.dba.dk/mobility/item/24216842", status=404))
    assert line["status"] == "REMOVED"
    assert line["externalId"] == "24216842"
    assert line["price"] is None


def test_tradera_available_ad():
    url = "https://www.tradera.com/item/1001/756327446/volkswagen-passat-gte-2018"
    line = tradera.parse_status(status_response("tradera_item_available.html", url), NOW)
    assert line["source"] == "TRADERA"
    assert line["externalId"] == "756327446"
    assert line["url"] == url
    assert line["status"] == "AVAILABLE"
    assert line["price"] == 149000
    assert line["currency"] == "SEK"


def test_tradera_ended_auction_is_ended_with_its_end_time():
    url = "https://www.tradera.com/item/1001/756303242/nissan-qashqai-2-1-6-dci-4x4"
    line = tradera.parse_status(status_response("tradera_item_ended.html", url), NOW)
    assert line["status"] == "ENDED"
    assert line["externalId"] == "756303242"
    assert line["endsAt"] == "2026-10-23T20:42:00Z"
    assert line["price"] == 70000


def test_tradera_redirect_to_the_category_page_is_removed():
    requested = "https://www.tradera.com/item/1001/1/x"
    line = tradera.parse_status(status_response("tradera_item_removed.html", "https://www.tradera.com/category/1001"), NOW, requested_url=requested)
    assert line["status"] == "REMOVED"
    assert line["externalId"] == "1"
    assert line["url"] == requested


def test_status_spiders_read_the_url_list_and_cap_it(tmp_path):
    urls = tmp_path / "dba.urls"
    urls.write_text("https://www.dba.dk/mobility/item/1\n\n# comment\nhttps://www.dba.dk/mobility/item/2\nhttps://www.dba.dk/mobility/item/3\n")
    spider = DbaStatusSpider(urls=str(urls))
    assert spider.feed_prefix == "dba_status"
    assert [r.url for r in spider.requests()] == [f"https://www.dba.dk/mobility/item/{i}" for i in (1, 2, 3)]
    assert 404 in spider.handle_httpstatus_list
    assert spider.custom_settings["DOWNLOAD_DELAY"] == 1.5
    capped = DbaStatusSpider(urls=str(urls), max_items="2")
    assert len(list(capped.requests())) == 2
    missing = TraderaStatusSpider(urls=str(tmp_path / "none.urls"))
    assert list(missing.requests()) == []
    assert missing.feed_prefix == "tradera_status"


def test_status_spider_callbacks_and_pipeline():
    spider = DbaStatusSpider(urls="/nonexistent")
    out = list(spider.parse_item(status_response("dba_item_sold.html", "https://www.dba.dk/mobility/item/25921343?utm=x"),
                                 requested_url="https://www.dba.dk/mobility/item/25921343?utm=x"))
    assert len(out) == 1 and out[0]["status"] == "SOLD" and out[0]["url"] == "https://www.dba.dk/mobility/item/25921343"
    stamped = StatusItemPipeline().process_item(out[0], spider)
    assert stamped["checkedAt"].endswith("Z")
    assert set(stamped) == {"schema", "source", "externalId", "url", "status", "price", "currency", "endsAt", "checkedAt"}
    tr = TraderaStatusSpider(urls="/nonexistent")
    out = list(tr.parse_item(status_response("tradera_item_ended.html", "https://www.tradera.com/item/1001/756303242/x"),
                             requested_url="https://www.tradera.com/item/1001/756303242/x"))
    assert out[0]["status"] == "ENDED"


def test_tradera_bot_challenge_is_no_verdict_and_stops_the_status_spider():
    """A challenge page proves nothing about the ad: never AVAILABLE, the pipeline drops the line, the spider stops."""
    import pytest
    from scrapy.exceptions import CloseSpider, DropItem
    url = "https://www.tradera.com/item/1001/757884256/kia-sorento"
    challenge = status_response("tradera_challenge.html", url)
    assert not tradera.is_challenge(status_response("tradera_item_available.html", url))
    line = tradera.parse_status(challenge, NOW)
    assert line["status"] is None
    spider = TraderaStatusSpider(urls="/nonexistent")
    with pytest.raises(DropItem):
        StatusItemPipeline().process_item(line, spider)
    with pytest.raises(CloseSpider) as closed:
        list(spider.parse_item(challenge, requested_url=url))
    assert closed.value.reason == "blocked"


def test_feed_stamp_comes_from_run_sh_when_given(monkeypatch):
    from announce_crawler.feeds import uri_params
    monkeypatch.setenv("ANNOUNCE_FEED_STAMP", "202612290101")
    assert uri_params({}, TraderaStatusSpider(urls="/nonexistent")) == {"prefix": "tradera_status", "stamp": "202612290101"}
    assert uri_params({}, DbaStatusSpider(urls="/nonexistent"))["prefix"] == "dba_status"
