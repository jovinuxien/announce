"""tradera.com: the category page is server-rendered HTML with one `div[data-item-card-id]` per item (title, link,
image, price, attribute spans, 'Inkom … sedan' or, for auctions, 'Sluttid 23 okt 17:59'); the item page embeds the
React server payload where `itemDetails` holds startDate, endDate and itemType as escaped JSON.
"""
import json
import re

from announce_crawler.items import new_item, new_status
from announce_crawler.parsing.text import amount, clean, digits, iso, relative_age, short_date

SOURCE = "TRADERA"
BASE = "https://www.tradera.com"
CATEGORY = "1001"            # Fordon > Bilar
ITEM_HREF = re.compile(r"^/item/(\d+)/(\d+)(?:/([^/?#]*))?")
YEAR = re.compile(r"^(19|20)\d{2}$")
MIL = re.compile(r"^([\d\s ]+)\s*mil$", re.IGNORECASE)
AUCTION_TYPES = {"auction", "auctionbin"}
FUELS = {"bensin", "diesel", "el", "hybrid", "hybrid bensin", "hybrid diesel", "laddhybrid", "etanol", "gas", "miljöbränsle/hybrid"}
GEARBOXES = {"automat", "manuell"}

ESCAPED = {
    "start": re.compile(r'startDate\\"\s*:\s*\\"([^"\\]+)'),
    "end": re.compile(r'endDate\\"\s*:\s*\\"([^"\\]+)'),
    "type": re.compile(r'itemType\\"\s*:\s*\\"([A-Za-z]+)'),
}


def is_challenge(response):
    """True when the site answered its bot challenge instead of the page (seen from 2026-11-20: a 200 with a 3 kB
    "Client Challenge" document that needs JavaScript). There is nothing to parse on it and nothing it proves: the
    spiders stop on it, they do not work around it."""
    title = clean(response.xpath('//title/text()').get())
    return title == "Client Challenge" or b"/_fs-ch-" in response.body[:4096]


def list_url(page=1, category=CATEGORY):
    return f"{BASE}/category/{category}?paging={page}"


def sale_type(item_type):
    return "AUCTION" if (item_type or "").lower() in AUCTION_TYPES else "FIXED_PRICE"


def parse_card(card, now=None):
    item_id = clean(card.attrib.get("data-item-card-id"))
    item_type = clean(card.attrib.get("data-item-type"))
    link = card.xpath('.//a[@data-testid="item-card-image"]')
    href = link.attrib.get("href") if link else None
    title = clean(link.attrib.get("title")) if link else None
    if not title:
        title = clean(card.xpath('.//a[contains(@class, "textTruncateTwoLines")]/text()').get())
    image = card.xpath('.//picture/source/@srcset').get()
    if image:
        image = image.split(",")[0].split()[0]       # the 1x medium-fit rendition
    else:
        image = card.xpath('.//img/@src').get()
    attributes = {"item_type": item_type} if item_type else {}
    # the attribute spans: class "...__VOdMwW__attribute" until 2026-10-17, "VOdMwW_attribute" since 2026-10-25 (the divider spans end in "_divider")
    parts = [clean(t) for t in card.xpath('.//*[contains(@class, "_attribute") and not(contains(@class, "_divider"))]/text()').getall()]
    parts = [p for p in parts if p]
    for p in parts:
        low = p.lower()
        if YEAR.match(p):
            attributes["model_year"] = p
        elif MIL.match(p):
            mil = digits(p)
            if mil is not None:
                attributes["km"] = mil * 10
        elif low in FUELS:
            attributes["fuel"] = p
        elif low in GEARBOXES:
            attributes["gearbox"] = p
    price = amount(card.xpath('.//*[@data-testid="price"]/text()').get())
    time_text = clean(" ".join(card.xpath('.//*[contains(@id, "-time")]//text()').getall()))
    published = None
    ends = None
    if time_text:
        if "inkom" in time_text.lower():
            published = relative_age(time_text, now)
        elif "sluttid" in time_text.lower():
            ends = short_date(time_text.split("Sluttid", 1)[-1], now, future=True)
    m = ITEM_HREF.match(href or "")
    return new_item(
        SOURCE,
        externalId=item_id or (m.group(2) if m else None),
        url=f"{BASE}{href.split('?', 1)[0]}" if href else (f"{BASE}/item/{item_id}" if item_id else None),
        title=title,
        brief=" · ".join(p for p in parts),
        imageUrl=image,
        price=price,
        currency="SEK",
        saleType=sale_type(item_type),
        endsAt=iso(ends),
        sourceCategory="Vehicles/Cars",
        attributes=attributes,
        addressRaw=None,
        publishedAt=iso(published),
    )


def parse_list(response, now=None):
    return [parse_card(card, now) for card in response.xpath('//div[@data-item-card-id]')]


def parse_detail(response, item):
    """Adds the exact start and end time from the server payload; leaves the item as it was when the markup changed."""
    body = response.text
    found = {k: rx.search(body) for k, rx in ESCAPED.items()}
    if found["end"]:
        item["endsAt"] = found["end"].group(1)
    if found["start"]:
        item["publishedAt"] = found["start"].group(1)
    if found["type"]:
        item["attributes"] = {**(item.get("attributes") or {}), "item_type": found["type"].group(1)}
        item["saleType"] = sale_type(found["type"].group(1))
    return item


# ---- status recheck of one item page (listing-status/1) ----------------------------------------------------------
# Survey 2026-10-25: an ended auction answers 200 with the ending-time paragraph reading "Avslutad 23 okt 20:42" and
# the JSON-LD offer saying OutOfStock; a live ad says InStock. An unknown item id answers 302 to the category page,
# so a final url off /item/ is REMOVED. The item page no longer embeds the escaped startDate/endDate payload, so the
# auction end comes from the ending-time text (null when absent).
ITEM_URL = re.compile(r"https://www\.tradera\.com/item/(\d+)/(\d+)")


def product_offer(response):
    for text in response.xpath('//script[@type="application/ld+json"]/text()').getall():
        try:
            data = json.loads(text)
        except ValueError:
            continue
        if data.get("@type") == "Product":
            offer = data.get("offers") or {}
            if isinstance(offer, list):
                offer = offer[0] if offer else {}
            price = offer.get("price")
            return (amount(str(price)) if price is not None else None), offer.get("priceCurrency"), (offer.get("availability") or "")
    return None, None, ""


def parse_status(response, now=None, requested_url=None):
    """The status line of one item page: REMOVED when the final url is not an item page (the site redirects an unknown
    id to its category) or on 404/410, ENDED on "Avslutad" / OutOfStock for an auction, SOLD on OutOfStock without it,
    AVAILABLE only on proof (a JSON-LD offer or the ending-time text); a page with neither (the bot challenge, a
    markup change) gets no status and the pipeline drops the line. Price from the JSON-LD offer, auction end from
    the ending-time text."""
    url = requested_url or response.url
    m = ITEM_URL.match(url) or ITEM_URL.match(response.url)
    line = new_status(SOURCE, externalId=m.group(2) if m else None, url=url.split("?", 1)[0], currency="SEK")
    if response.status in (404, 410) or not ITEM_URL.match(response.url):
        line["status"] = "REMOVED"
        return line
    price, currency, availability = product_offer(response)
    ending = clean(" ".join(response.xpath('//p[contains(@class, "endingTime")]//text()').getall()))
    ended = bool(ending) and ending.lower().startswith("avslutad")
    if ended:
        line["status"] = "ENDED"
        line["endsAt"] = iso(short_date(ending.split(None, 1)[-1], now))
    elif "outofstock" in availability.lower():
        line["status"] = "SOLD"
    elif availability or ending:
        line["status"] = "AVAILABLE"
        if ending:
            line["endsAt"] = iso(short_date(ending, now, future=True))
    else:
        return line                # no verdict: neither an offer nor an ending time on the page
    line["price"] = price
    if currency:
        line["currency"] = currency
    return line
