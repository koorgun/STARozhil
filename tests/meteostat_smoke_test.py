import json
import tempfile
import time
import urllib.request
from datetime import datetime
from pathlib import Path
import pandas as pd
import pandas.io.common as pandas_common

requests_log = []
_original_urlopen = urllib.request.urlopen

class CountedResponse:
    def __init__(self, response, entry):
        self._response, self._entry = response, entry
    def read(self, *args, **kwargs):
        data = self._response.read(*args, **kwargs)
        self._entry["bytes_read"] += len(data or b"")
        return data
    def readinto(self, buffer):
        count = self._response.readinto(buffer)
        self._entry["bytes_read"] += count or 0
        return count
    def __getattr__(self, name):
        return getattr(self._response, name)
    def __enter__(self):
        self._response.__enter__()
        return self
    def __exit__(self, *args):
        return self._response.__exit__(*args)

def counted_urlopen(url, *args, **kwargs):
    request_url = url.full_url if hasattr(url, "full_url") else str(url)
    response = _original_urlopen(url, *args, **kwargs)
    entry = {"url": request_url, "status": getattr(response, "status", None),
             "content_length": response.headers.get("Content-Length"), "bytes_read": 0}
    requests_log.append(entry)
    return CountedResponse(response, entry)

urllib.request.urlopen = counted_urlopen
pandas_common.urlopen = counted_urlopen
from meteostat import Point, Daily
from meteostat.interface.base import Base

cache_dir = tempfile.mkdtemp(prefix="meteostat-weathrun-")
Base.cache_dir = cache_dir
Base.max_age = 86400
Base.autoclean = False
start, end = datetime(1996, 1, 1), datetime(2025, 12, 31)

def run_point(lat, lon, model=False, flags=True):
    return Daily(Point(lat, lon), start, end, model=model, flags=flags)

lat, lon = 48.4802, 135.0719
t0 = time.perf_counter()
all_df = run_point(lat, lon, model=True, flags=True).fetch()
all_elapsed = round(time.perf_counter() - t0, 3)
all_request_count = len(requests_log)
all_flag_hits = {name: int(all_df[name].fillna("").astype(str).str.contains("G").sum())
                 for name in ("tmin_flag", "tmax_flag", "prcp_flag") if name in all_df.columns}

t1 = time.perf_counter()
series = run_point(lat, lon, model=False, flags=True)
df = series.fetch()
observed_elapsed = round(time.perf_counter() - t1, 3)
observed_request_count = len(requests_log) - all_request_count
if not isinstance(df.index, pd.DatetimeIndex):
    raise RuntimeError(f"Unexpected result index: {type(df.index).__name__}")

metrics, full_period, remaining_model_values = {}, {}, {}
day = df[(df.index.month == 12) & (df.index.day == 16)]
for name in ("tmin", "tmax", "prcp"):
    values = day[name].dropna()
    metrics[name] = {"valid_years": int(values.index.year.nunique()),
                     "mean": round(float(values.mean()), 2) if len(values) else None,
                     "valid_values": int(values.count())}
    period_values = df[name].dropna()
    full_period[name] = {"valid_days": int(period_values.count()),
                         "valid_years": int(period_values.index.year.nunique())}
    flag_name = name + "_flag"
    if flag_name in df.columns:
        model_mask = df[flag_name].fillna("").astype(str).str.contains("G")
        remaining_model_values[name] = int(df.loc[model_mask, name].notna().sum())

leap_rows = int(((df.index.month == 2) & (df.index.day == 29)).sum())
t2 = time.perf_counter()
repeat = run_point(lat, lon, model=False, flags=True).fetch()
repeat_elapsed = round(time.perf_counter() - t2, 3)
repeat_requests = len(requests_log) - all_request_count - observed_request_count

locations = [
    ("Moscow", 55.7558, 37.6173),
    ("Vladivostok", 43.1155, 131.8855),
    ("Yakutsk", 62.0355, 129.6755),
    ("Sochi", 43.5855, 39.7231),
    ("Kaliningrad", 54.7104, 20.4522),
]
location_results = []
for name, city_lat, city_lon in locations:
    before = len(requests_log)
    started = time.perf_counter()
    city_series = run_point(city_lat, city_lon, model=False, flags=False)
    city_df = city_series.fetch()
    elapsed = round(time.perf_counter() - started, 3)
    city_requests = requests_log[before:]
    station_ids = []
    for item in city_requests:
        url = item["url"]
        if "/daily/" in url and ".map." not in url:
            station_ids.append(url.rsplit("/daily/", 1)[1].split(".", 1)[0])
    location_results.append({
        "city": name,
        "station_ids": station_ids,
        "rows": int(len(city_df)),
        "valid_days": {p: int(city_df[p].notna().sum()) if p in city_df.columns else 0
                       for p in ("tmin", "tmax", "prcp")},
        "http_requests": len(city_requests),
        "download_bytes": sum(x["bytes_read"] for x in city_requests),
        "seconds": elapsed,
    })

cache_files = [p for p in Path(cache_dir).rglob("*") if p.is_file()]
cache_bytes = sum(p.stat().st_size for p in cache_files)
statuses = [x["status"] for x in requests_log]
total_bytes = sum(x["bytes_read"] for x in requests_log)

def blocked_urlopen(*args, **kwargs):
    raise AssertionError("Unexpected network access during cached/offline repeat")
urllib.request.urlopen = blocked_urlopen
pandas_common.urlopen = blocked_urlopen
offline_checks = {}
for name, city_lat, city_lon in [("Khabarovsk", lat, lon)] + locations:
    try:
        cached = run_point(city_lat, city_lon, model=False, flags=False).fetch()
        offline_checks[name] = {"ok": len(cached) > 0, "rows": int(len(cached))}
    except Exception as exc:
        offline_checks[name] = {"ok": False, "error": repr(exc)}

result = {
    "library_version": __import__("meteostat").__version__,
    "pandas_version": pd.__version__,
    "period": {"start": "1996-01-01", "end": "2025-12-31"},
    "khabarovsk_model_true_bot_like": {
        "seconds": all_elapsed, "rows": int(len(all_df)),
        "model_flagged_values": all_flag_hits, "requests": all_request_count,
    },
    "khabarovsk_model_false_observed_only": {
        "seconds": observed_elapsed, "rows": int(len(df)),
        "additional_requests": observed_request_count,
        "remaining_non_null_model_values": remaining_model_values,
        "full_period_coverage": full_period,
        "december_16_statistics": metrics, "february_29_rows": leap_rows,
    },
    "khabarovsk_repeat": {
        "seconds": repeat_elapsed, "additional_http_requests": repeat_requests,
        "same_row_count": len(repeat) == len(df),
    },
    "other_locations": location_results,
    "initial_downloads": {
        "requests": len(requests_log), "all_statuses_200": all(x == 200 for x in statuses),
        "bytes_read": total_bytes, "cache_files": len(cache_files),
        "cache_bytes": cache_bytes, "urls": requests_log,
    },
    "offline_cached_repeat": offline_checks,
}
print(json.dumps(result, ensure_ascii=False, indent=2))

if len(df) == 0: raise SystemExit("FAIL: no observed-only Meteostat rows for Khabarovsk")
if any(status != 200 for status in statuses): raise SystemExit("FAIL: non-200 download")
if repeat_requests != 0: raise SystemExit("FAIL: Khabarovsk cached repeat used the network")
if any(remaining_model_values.values()): raise SystemExit("FAIL: model values were not filtered")
if any(not item["ok"] for item in offline_checks.values()):
    raise SystemExit("FAIL: one or more cached locations failed offline")
if any(item["rows"] == 0 for item in location_results):
    raise SystemExit("FAIL: one or more sample cities returned no data")
