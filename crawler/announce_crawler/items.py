"""The item every spider yields: the importer's own shape, schema crawled-item/2 (doc/crawled-listings.md section 4).

Plain dicts with these keys; the pipeline stamps the schema and the crawl time and enforces the shared rules.
"""
SCHEMA = "crawled-item/2"

FIELDS = (
    "schema", "source", "externalId", "url", "title", "brief", "imageUrl", "price", "currency", "saleType", "endsAt",
    "sourceCategory", "attributes", "addressRaw", "publishedAt", "crawledAt",
)

BRIEF_LENGTH = 255
TITLE_LENGTH = 255


def new_item(source, **fields):
    """A v2 item with every key present (None when unknown) so the feed lines are uniform."""
    item = {k: None for k in FIELDS}
    item["schema"] = SCHEMA
    item["source"] = source
    item["attributes"] = {}
    item["saleType"] = "FIXED_PRICE"
    item.update(fields)
    return item


# ---- status feed (schema listing-status/1): one line per rechecked item page, doc/crawled-listings.md section 4c ----
STATUS_SCHEMA = "listing-status/1"

STATUS_FIELDS = ("schema", "source", "externalId", "url", "status", "price", "currency", "endsAt", "checkedAt")

STATUSES = ("AVAILABLE", "SOLD", "ENDED", "REMOVED")


def new_status(source, **fields):
    """A listing-status/1 line with every key present (None when unknown)."""
    item = {k: None for k in STATUS_FIELDS}
    item["schema"] = STATUS_SCHEMA
    item["source"] = source
    item.update(fields)
    return item
