"""Validate opt-in physical-device evidence and summarize it in the run directory."""
import argparse
import json
import math
import statistics
from pathlib import Path


def records(path, prefix):
    return [json.loads(line.split(prefix, 1)[1]) for line in path.read_text(errors="replace").splitlines() if prefix in line]


def validate_runs(group, sample, expected_bytes, runs, succeeded, require_display=False, require_release=False, expected_hash=None, budget=None):
    if not succeeded:
        raise ValueError(f"Test did not succeed: {sample}")
    if len(group) != runs or any(type(r["run"]) is not int for r in group) or {r["run"] for r in group} != set(range(1, runs + 1)):
        raise ValueError(f"Missing or duplicate runs: {sample}")
    for row in group:
        if row["sample"] != sample or "-physical-release" not in row["platform"] or row["source_bytes"] != expected_bytes:
            raise ValueError(f"Wrong environment or fixture: {sample}")
        if expected_hash is not None and row.get("source_sha256") != expected_hash:
            raise ValueError(f"Wrong or missing source hash: {sample}")
        values = [row[key] for key in ("import_ms", "open_ms", "peak_app_mib", "main_gap_ms")] + row["navigation_ms"]
        if require_display and "first_display_ms" not in row:
            raise ValueError(f"Missing first-display evidence: {sample}")
        if "first_display_ms" in row:
            values.append(row["first_display_ms"])
            if row["first_display_ms"] < row["open_ms"] or type(row.get("thermal_state")) is not int or row["thermal_state"] not in (0, 1, 2, 3) or not isinstance(row.get("low_power_mode"), bool):
                raise ValueError(f"Invalid display/environment metrics: {sample}")
        if not sample.startswith("comic"):
            values.append(row["miss_ms"])
        if require_release and not all(row[key] is True for key in ("webviews_released_after_close", "images_released_after_close")):
            raise ValueError(f"Reader resource release failed: {sample}")
        if len(row["navigation_ms"]) != 10 or not all(isinstance(v, (int, float)) and not isinstance(v, bool) and math.isfinite(v) and v >= 0 for v in values):
            raise ValueError(f"Invalid metrics: {sample}")
        if budget:
            if row.get("device_model") != budget["device_model"] or row.get("thermal_state", 99) > budget["max_thermal_state"] or row.get("low_power_mode") is not budget["low_power_mode"]:
                raise ValueError(f"Wrong budget device/thermal/power conditions: {sample}")
            limits = dict(budget["limits"])
            for prefix, overrides in budget.get("prefix_overrides", {}).items():
                if sample.startswith(prefix): limits.update(overrides)
            for metric, limit in limits.items():
                if metric == "miss_ms" and sample.startswith("comic"): continue
                value = max(row["navigation_ms"]) if metric == "navigation_max_ms" else row[metric]
                if not isinstance(value, (int, float)) or isinstance(value, bool) or not math.isfinite(value) or value < 0 or value > limit:
                    raise ValueError(f"Regression guard exceeded: {sample} run {row['run']} {metric}={value}, limit={limit}")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("directory", type=Path)
    parser.add_argument("--runs", type=int, default=3)
    parser.add_argument("--churn-log", default="MixedSessions.log")
    parser.add_argument("--ebook-manifest", type=Path)
    parser.add_argument("--require-display-capture", action="store_true", help="Require post-screen-update first-display capture timings in every run")
    parser.add_argument("--budget", type=Path, help="Explicit fixed-device engineering regression guard; also requires source hashes and display captures")
    parser.add_argument("--additional-directory", type=Path, action="append", default=[], help="Prefer newer logs from follow-up runs in order, preserving all originals")
    args = parser.parse_args()
    budget = json.loads(args.budget.read_text()) if args.budget else None
    if budget and budget.get("schema") != 1: raise SystemExit("Unsupported budget schema")
    root = Path(__file__).resolve().parents[3]
    manifest = {row["name"]: row for row in json.loads((root / "artifacts/document-performance/manifest.json").read_text())}
    names = {"PDFSmall": "pdf-small", "PDFLarge": "pdf-large", "PDFImages": "pdf-images", "EPUBSmall": "epub-small", "EPUBLarge": "epub-large", "EPUBLongChapter": "epub-long-chapter"}
    if args.ebook_manifest:
        manifest = json.loads(args.ebook_manifest.read_text())["samples"]
        names = {"ComicSmall":"comic-basic.cbz", "ComicRAR5":"comic-basic-rar5.cbr", "ComicLarge":"comic-large.cbz", "ComicSolidLarge":"comic-solid-large.cbr", "ComicGiant":"comic-giant.cbz", "KindleLong":"kindle-performance-long.mobi", "KindleImages":"kindle-performance-images.mobi", "KindleIllustrated":"kindle-performance-illustrated.mobi", "KindleHuff":"kindle-huff.mobi", "KindleKF8":"kindle-kf8.azw3", "KindleMixed":"kindle-mixed.mobi"}
    rows = []
    lines = ["# iOS physical-device document measurements", "", "Renderer readiness and optional post-update viewport capture, not hardware first pixel. Warm OS caches. App physical footprint excludes WebKit child processes and GPU. Navigation polling resolution is 10 ms.", "", "| Sample | Runs | Import median ms | Ready median ms | First display median ms | Navigation median / max ms | Full miss median ms | App peak MiB |", "|---|---:|---:|---:|---:|---:|---:|---:|"]
    for test, sample in names.items():
        log = args.directory / (test + ".log")
        for directory in args.additional_directory:
            if (directory / log.name).exists():
                log = directory / log.name
        group = records(log, "XLIB_DOC_PERF ")
        try:
            validate_runs(group, sample, manifest[sample]["bytes"], args.runs,
                          "** TEST EXECUTE SUCCEEDED **" in log.read_text(errors="replace"),
                          args.require_display_capture or bool(budget), bool(args.ebook_manifest),
                          manifest[sample]["sha256"] if budget else None, budget)
        except (ValueError, KeyError, TypeError) as error:
            raise SystemExit(str(error)) from error
        nav = [v for row in group for v in row["navigation_ms"]]
        med = lambda key: statistics.median(r[key] for r in group)
        miss = f"{med('miss_ms'):.1f}" if "miss_ms" in group[0] else "N/A"
        display = f"{med('first_display_ms'):.1f}" if all("first_display_ms" in r for r in group) else "not recorded"
        lines.append(f"| {sample} | {len(group)} | {med('import_ms'):.1f} | {med('open_ms'):.1f} | {display} | {statistics.median(nav):.1f} / {max(nav):.1f} | {miss} | {max(r['peak_app_mib'] for r in group):.1f} |")
        rows.extend(group)
    churn_path = args.directory / args.churn_log
    for directory in args.additional_directory:
        if (directory / args.churn_log).exists():
            churn_path = directory / args.churn_log
    churn = records(churn_path, "XLIB_DOC_CHURN ")
    if len(churn) != 1 or len(churn[0]["cycles"]) != 30 or "** TEST EXECUTE SUCCEEDED **" not in churn_path.read_text(errors="replace"):
        raise SystemExit("Missing successful 30-cycle mixed-session evidence")
    cycles = churn[0]["cycles"]
    if [r["cycle"] for r in cycles] != list(range(1, 31)) or not all(r["web_released"] for r in cycles):
        raise SystemExit("Mixed-session release checks failed")
    lines += ["", f"Mixed sessions: 30 cycles in {churn[0]['elapsed_ms']/1000:.1f} s; all chapter WebViews released. Closed-app footprint: {cycles[0]['closed_app_mib']:.1f} MiB first, {cycles[-1]['closed_app_mib']:.1f} MiB last, {max(r['closed_app_mib'] for r in cycles):.1f} MiB maximum. Framework caches and GPU memory are outside the release assertion."]
    if budget: lines += ["", "Fixed-device engineering regression guard: PASS. " + budget["scope"]]
    (args.directory / "measurements.json").write_text(json.dumps({"samples": rows, "mixed_sessions": churn[0]}, indent=2) + "\n")
    (args.directory / "results.md").write_text("\n".join(lines) + "\n")
    print("\n".join(lines))


if __name__ == "__main__":
    main()
