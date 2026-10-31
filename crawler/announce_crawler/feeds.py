"""Feed URI parameters: the file prefix the importer keys on (`dba`, `tradera` for a crawl; `dba_status`,
`tradera_status` for a recheck) and the run stamp."""
from datetime import datetime


def uri_params(params, spider):
    prefix = getattr(spider, "feed_prefix", None) or getattr(spider, "source", spider.name)
    return {**params, "prefix": prefix, "stamp": datetime.now().strftime("%Y%m%d%H%M")}
