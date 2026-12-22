#!/usr/bin/env python3
"""Build a reusable 30-year observed-only Meteostat climate normal dataset."""
import argparse
import gzip
import json
import sys
from datetime import datetime, timezone
from pathlib import Path

import pandas as pd
import meteostat
from meteostat import Daily, Point


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--id", default="khabarovsk")
    parser.add_argument("--name", default="Хабаровск")
    parser.add_argument("--region", default="Хабаровский край")
    parser.add_argument("--lat", type=float, default=48.4802)
    parser.add_argument("--lon", type=float, default=135.0719)
    parser.add_argument("--start-year", type=int, default=1996)
    parser.add_argument("--end-year", type=int, default=2025)
    parser.add_argument("--out-dir", default="data/climate")
    args = parser.parse_args()

    if args.end_year - args.start_year != 29:
        raise SystemExit("The climate window must contain exactly 30 calendar years.")

    start = datetime(args.start_year, 1, 1)
    end = datetime(args.end_year, 12, 31)
    # Point/Daily is Meteostat's own station-selection and aggregation path.
    # model=False excludes model-filled values; flags=True preserves provenance flags.
    point = Point(args.lat, args.lon)
    series = Daily(point, start, end, model=False, flags=True)
    df = series.fetch()
    if df.empty:
        raise SystemExit("Meteostat returned no daily observations.")

    required = ("tmin", "tmax", "prcp")
    for field in required:
        if field not in df.columns:
            df[field] = pd.NA

    df = df.sort_index()
    df.index = pd.to_datetime(df.index)
    df.index.name = "date"

    # Save the exact observed-only daily series used for the climate calculation.
    raw_path = Path(args.out_dir) / "raw" / f"{args.id}_{args.start_year}-{args.end_year}.csv.gz"
    raw_path.parent.mkdir(parents=True, exist_ok=True)
    raw_csv = df.reset_index().to_csv(index=False, date_format="%Y-%m-%d")
    with gzip.open(raw_path, "wt", encoding="utf-8", newline="") as stream:
        stream.write(raw_csv)

    records = []
    calendar = pd.date_range("2000-01-01", "2000-12-31", freq="D")
    for calendar_date in calendar:
        month, day = calendar_date.month, calendar_date.day
        subset = df[(df.index.month == month) & (df.index.day == day)]
        row = {"month": month, "day": day}

        for field, out_name in (("tmin", "tmin_mean_c"), ("tmax", "tmax_mean_c"),
                                ("prcp", "prcp_mean_mm")):
            values = pd.to_numeric(subset[field], errors="coerce").dropna()
            row[out_name] = round(float(values.mean()), 2) if len(values) else None
            row[out_name.replace("_mean_", "_years_").replace("_c", "").replace("_mm", "")] = int(values.index.year.nunique())

        low = pd.to_numeric(subset["tmin"], errors="coerce").dropna()
        high = pd.to_numeric(subset["tmax"], errors="coerce").dropna()
        if len(low):
            minimum = float(low.min())
            row["record_min_c"] = round(minimum, 2)
            row["record_min_year"] = int(min(y for y, v in zip(low.index.year, low) if float(v) == minimum))
        else:
            row["record_min_c"] = None
            row["record_min_year"] = None
        if len(high):
            maximum = float(high.max())
            row["record_max_c"] = round(maximum, 2)
            row["record_max_year"] = int(min(y for y, v in zip(high.index.year, high) if float(v) == maximum))
        else:
            row["record_max_c"] = None
            row["record_max_year"] = None
        records.append(row)

    # The leap-day row is present because the reference calendar is a leap year.
    if len(records) != 366 or records[59]["month"] != 2 or records[59]["day"] != 29:
        raise SystemExit("Internal error: calendar table must contain 366 rows including Feb 29.")

    valid_counts = {
        field: int(pd.to_numeric(df[field], errors="coerce").notna().sum())
        for field in required
    }
    dataset = {
        "schema_version": 1,
        "location": {
            "id": args.id, "name": args.name, "region": args.region,
            "latitude": args.lat, "longitude": args.lon
        },
        "period": {"start": start.date().isoformat(), "end": end.date().isoformat(),
                   "years": 30},
        "source": {
            "provider": "Meteostat",
            "library": "meteostat",
            "library_version": meteostat.__version__,
            "retrieval_method": "Point + Daily",
            "selected_station_ids": [str(station_id) for station_id in point.stations],
            "model_values_included": False,
            "calculation": "arithmetic mean by calendar day; null values excluded per metric",
            "raw_observations_file": str(raw_path).replace("\\", "/")
        },
        "generated_at_utc": datetime.now(timezone.utc).isoformat(timespec="seconds"),
        "observation_counts": valid_counts,
        "calendar_days": records
    }

    out_path = Path(args.out_dir) / f"{args.id}_{args.start_year}-{args.end_year}.json"
    out_path.parent.mkdir(parents=True, exist_ok=True)
    out_path.write_text(json.dumps(dataset, ensure_ascii=False, separators=(",", ":")) + "\n",
                        encoding="utf-8")

    # Structural and semantic checks before the workflow may publish the files.
    loaded = json.loads(out_path.read_text(encoding="utf-8"))
    assert len(loaded["calendar_days"]) == 366
    assert loaded["calendar_days"][59]["month"] == 2 and loaded["calendar_days"][59]["day"] == 29
    assert all(r["tmin_years"] >= 0 and r["tmax_years"] >= 0 and r["prcp_years"] >= 0
               for r in loaded["calendar_days"])
    assert loaded["source"]["model_values_included"] is False
    print(json.dumps({
        "json_file": str(out_path), "raw_file": str(raw_path),
        "calendar_rows": len(records), "valid_observations": valid_counts,
        "february_29": loaded["calendar_days"][59],
        "json_bytes": out_path.stat().st_size, "raw_gzip_bytes": raw_path.stat().st_size,
        "meteostat_version": meteostat.__version__
    }, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
