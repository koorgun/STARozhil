#!/usr/bin/env python3
"""Check that the Android port follows Meteostat 1.6.8 Point + Daily selection/projection."""
import csv
import gzip
import io
import json
import math
import tempfile
import urllib.error
import urllib.request
from datetime import datetime
from pathlib import Path

import numpy as np
import pandas as pd
from meteostat import Daily, Point
from meteostat.interface.base import Base
from meteostat.interface.stations import Stations

Base.cache_dir = tempfile.mkdtemp(prefix="starozhil-point-parity-")
Base.max_age = 86400
Base.autoclean = False

START = datetime(1996, 1, 1)
END = datetime(2025, 12, 31)
METRICS = ("tmin", "tmax", "prcp")
LOCATIONS = [
    ("Khabarovsk", 48.4802, 135.0719),
    ("Moscow", 55.7558, 37.6173),
    ("Vladivostok", 43.1155, 131.8855),
    ("Yakutsk", 62.0355, 129.6755),
    ("Sochi", 43.5855, 39.7231),
    ("Kaliningrad", 54.7104, 20.4522),
]


def android_port_station_ids(lat, lon):
    nearby = Stations().nearby(lat, lon, 35000).fetch()
    altitude = nearby.head(4)["elevation"].mean()
    unfiltered = nearby[abs(altitude - nearby["elevation"]) <= 350]
    inventory = Stations().nearby(lat, lon, 35000).inventory("daily", (START, END)).fetch()
    inventory = inventory[abs(altitude - inventory["elevation"]) <= 350]
    if len(inventory.index) < 4:
        unfiltered = unfiltered.loc[~unfiltered.index.isin(inventory.index)]
        inventory = pd.concat((inventory, unfiltered.head(4 - len(inventory.index))))
    inventory = inventory.copy()
    inventory["score"] = (
        (1 - inventory["distance"] / 35000) * 0.6
        + (1 - abs(altitude - inventory["elevation"]) / 350) * 0.4
    )
    inventory = inventory.sort_values("score", ascending=False)
    return list(inventory.index[:4])


_raw_file_cache = {}


def raw_gzip_rows(url):
    if url not in _raw_file_cache:
        request = urllib.request.Request(url, headers={"User-Agent": "STARozhil-parity-test"})
        try:
            with urllib.request.urlopen(request, timeout=60) as response:
                _raw_file_cache[url] = response.read()
        except urllib.error.HTTPError as error:
            if error.code == 404:
                _raw_file_cache[url] = None
            else:
                raise
    compressed = _raw_file_cache[url]
    if compressed is None:
        return None
    with gzip.GzipFile(fileobj=io.BytesIO(compressed)) as stream:
        return list(csv.reader(io.TextIOWrapper(stream, encoding="utf-8")))


def android_port_raw_csv_projection(station_ids):
    projected = {}
    for station_id in station_ids:
        daily_rows = raw_gzip_rows(f"https://bulk.meteostat.net/v2/daily/{station_id}.csv.gz")
        flag_rows = raw_gzip_rows(f"https://bulk.meteostat.net/v2/daily/{station_id}.map.csv.gz")
        if daily_rows is None or flag_rows is None:
            continue
        flags_by_date = {row[0][:10]: row for row in flag_rows if row}
        for row in daily_rows:
            if len(row) < 5:
                continue
            date = row[0][:10]
            if not ("1996-01-01" <= date <= "2025-12-31"):
                continue
            flags = flags_by_date.get(date)
            if flags is None:
                continue
            target = projected.setdefault(date, {"tmin": None, "tmax": None, "prcp": None})
            for metric, column in (("tmin", 2), ("tmax", 3), ("prcp", 4)):
                if target[metric] is not None or len(flags) <= column or len(row) <= column:
                    continue
                flag = flags[column].strip()
                if not flag or flag.lower() in {"nan", "none", "null", "na", "n/a", "#n/a"} or "G" in flag:
                    continue
                try:
                    value = float(row[column])
                except (TypeError, ValueError):
                    continue
                if math.isfinite(value):
                    target[metric] = round(value, 1)
    if not projected:
        return pd.DataFrame(index=pd.DatetimeIndex([]), columns=METRICS, dtype="float64")
    frame = pd.DataFrame.from_dict(projected, orient="index")
    frame.index = pd.to_datetime(frame.index)
    return frame.sort_index()[list(METRICS)]


def android_port_projection(station_ids):
    raw = Daily(station_ids, START, END, model=False, flags=True).fetch()
    if raw.empty:
        return pd.DataFrame(columns=METRICS)
    if isinstance(raw.index, pd.MultiIndex):
        dates = raw.index.get_level_values("time").unique().sort_values()
    else:
        dates = raw.index.unique().sort_values()
    projected = pd.DataFrame(index=dates, columns=METRICS, dtype="float64")
    for station_id in station_ids:
        if isinstance(raw.index, pd.MultiIndex):
            try:
                station_frame = raw.xs(station_id, level="station")
            except KeyError:
                continue
        else:
            station_frame = raw
        for metric in METRICS:
            projected[metric] = projected[metric].combine_first(
                station_frame[metric].reindex(dates)
            )
    # Meteostat 1.6.8 rounds the nearest-station projection to one decimal place.
    return projected.round(1)


def main():
    results = []
    for name, lat, lon in LOCATIONS:
        point = Point(lat, lon)
        reference_series = Daily(point, START, END, model=False, flags=True)
        reference = reference_series.fetch()
        reference_ids = list(point.stations)
        port_ids = android_port_station_ids(lat, lon)
        if port_ids != reference_ids:
            raise AssertionError(
                f"{name}: station mismatch; Android-port={port_ids}, Meteostat={reference_ids}"
            )

        projected = android_port_projection(port_ids)
        raw_csv_projection = android_port_raw_csv_projection(port_ids)
        mismatches = {}
        raw_csv_mismatches = {}
        dates = reference.index.union(projected.index).union(raw_csv_projection.index).sort_values()
        expected = reference.reindex(dates)
        projected = projected.reindex(dates)
        raw_csv_projection = raw_csv_projection.reindex(dates)
        for metric in METRICS:
            left = projected[metric].to_numpy(dtype=float)
            right = expected[metric].to_numpy(dtype=float)
            raw_left = raw_csv_projection[metric].to_numpy(dtype=float)
            mismatches[metric] = int((~np.isclose(left, right, rtol=0, atol=1e-8, equal_nan=True)).sum())
            raw_csv_mismatches[metric] = int((~np.isclose(raw_left, right, rtol=0, atol=1e-8, equal_nan=True)).sum())
        if any(mismatches.values()):
            raise AssertionError(f"{name}: station projection differs: {mismatches}")
        if any(raw_csv_mismatches.values()):
            raise AssertionError(f"{name}: raw CSV parser differs: {raw_csv_mismatches}")

        results.append({
            "location": name,
            "station_ids": port_ids,
            "daily_rows": int(len(reference)),
            "station_selection_match": True,
            "daily_projection_mismatches": mismatches,
            "raw_csv_parser_mismatches": raw_csv_mismatches,
        })

    output = {
        "meteostat_version": __import__("meteostat").__version__,
        "period": {"start": "1996-01-01", "end": "2025-12-31"},
        "algorithm": "Point + Daily; model=False; flags=True; nearest; 35 km; 350 m; max 4",
        "results": results,
        "passed": True,
    }
    text = json.dumps(output, ensure_ascii=False, indent=2)
    print(text)
    Path("meteostat-android-port-parity.json").write_text(text + "\n", encoding="utf-8")


if __name__ == "__main__":
    main()
