"""Feed URI parameters: the file prefix the importer keys on (`dba`, `tradera` for a crawl; `dba_status`,
`tradera_status` for a recheck) and the run stamp. run.sh passes its own stamp in ANNOUNCE_FEED_STAMP so it knows the exact file each spider
writes and renames that one only."""
import os
from datetime import datetime


def uri_params(params, spider):
    prefix = getattr(spider, "feed_prefix", None) or getattr(spider, "source", spider.name)
    return {**params, "prefix": prefix, "stamp": os.environ.get("ANNOUNCE_FEED_STAMP") or datetime.now().strftime("%Y%m%d%H%M")}
