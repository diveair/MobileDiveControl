"""Append or refresh S25 measurement rows. Run with saved benchmark summary.json paths."""
from contextlib import contextmanager
from datetime import date, datetime
import hashlib
import json
import os
from pathlib import Path
import re
import sys
import tempfile

workspace = Path(__file__).resolve().parents[1]
ledger = workspace / "docs/performance/S25_UHD60_EXPERIMENT_REVIEW.md"
begin = "<!-- s25-run-register -->"
end = "<!-- /s25-run-register -->"


@contextmanager
def ledger_lock():
    # The measurement process and the reviewer can finish at the same time.
    key = hashlib.sha256(os.path.normcase(str(ledger.resolve())).encode()).hexdigest()
    with (Path(tempfile.gettempdir()) / f"s25-ledger-{key}.lock").open("a+b") as lock:
        lock.seek(0)
        if os.name == "nt":
            import msvcrt
            msvcrt.locking(lock.fileno(), msvcrt.LK_LOCK, 1)
        else:
            import fcntl
            fcntl.flock(lock, fcntl.LOCK_EX)
        yield  # Closing the file also releases the OS lock after an exception.


def replace_ledger(content):
    temporary = ledger.with_suffix(".md.tmp")
    temporary.write_text(content, encoding="utf-8", newline="\n")
    temporary.replace(ledger)


def decision(title, observation, outcome, day=None):
    for field in (title, observation, outcome):
        if not field.strip() or any(c in field for c in "|\r\n"):
            raise ValueError("Each decision needs three nonempty, single-line table cells.")
    day = day or date.today()
    heading = f"### Engineering decisions for {day:%B} {day.day}, {day.year}"
    with ledger_lock():
        original = ledger.read_text(encoding="utf-8")
        text = original
        if heading not in text.splitlines():
            marker = "### Unplugged run register"
            assert text.count(marker) == 1
            table = "| # | Experiment | What the S25 measured | Outcome |\n|---:|---|---|---|"
            text = text.replace(marker, f"{heading}\n\n{table}\n\n{marker}")
        start = text.index("|---:", text.index(heading+"\n"))
        stop = text.index("\n\n", start)
        rows = re.findall(r"^\| (\d+) \| (.*?) \| (.*?) \| (.*?) \|$", text[start:stop], re.M)
        for _, name, prior_observation, prior_outcome in rows:
            if name == title:
                if (prior_observation, prior_outcome) != (observation, outcome):
                    raise ValueError("This title already records different evidence. Give the follow-up its own title.")
                return
        number = int(rows[-1][0]) + 1 if rows else 1
        replace_ledger(text[:stop]+f"\n| {number} | {title} | {observation} | {outcome} |"+text[stop:])


def update(completed=None):
    with ledger_lock():
        update_register(completed)


def update_matched_comparisons(results):
    """Keep shutter-matched sensor comparisons in the ledger when local traces are archived."""
    start = "<!-- s25-matched-temperature -->"
    finish = "<!-- /s25-matched-temperature -->"
    with ledger_lock():
        original = ledger.read_text(encoding="utf-8")
        before, section = original.split(start)
        prior, after = section.split(finish)
        rows = {}
        for line in prior.splitlines():
            cols = [v.strip() for v in line.split("|")]
            if len(cols) == 8 and cols[1].startswith("`"):
                rows[(cols[1], cols[2])] = line
        for pair in results.get("comparisons", ()):
            if pair.get("matchedStart") is not True:
                continue
            app, native = pair["app"], pair["native"]
            if not all(re.fullmatch(r"[A-Za-z0-9_-]+", run) for run in (app, native)):
                raise ValueError("Invalid benchmark run name")
            arms = [results[app], results[native]]
            if arms[0]["variant"] not in ("regular", "lab") or arms[1]["variant"] != "samsung":
                raise ValueError("Expected an app and its Samsung reference")
            checkpoints = [{int(k): v for k, v in r["checkpoints"].items()} for r in arms]
            zeros = [c.get(0, {}) for c in checkpoints]
            if any(z.get("source") != "synchronous" for z in zeros):
                continue
            if (zeros[0]["halBatteryDeciC"] != zeros[1]["halBatteryDeciC"]
                    or abs(zeros[0]["skinDeciC"] - zeros[1]["skinDeciC"]) > 3):
                continue
            values = []
            for seconds in (240, 480):
                points = [c.get(seconds, {}) for c in checkpoints]
                if (all(p.get("source") == "synchronous" for p in points)
                        and all(r["savedSeconds"] >= seconds for r in arms)):
                    rises = [p["halBatteryDeciC"] - z["halBatteryDeciC"] for p, z in zip(points, zeros)]
                    delta = rises[0] - rises[1]
                    values += [f"{delta / 10:+.1f}", f"{abs(delta) / 10:.1f}"]
                else:
                    values += ["—", "—"]
            if any(v != "—" for v in values):
                key = (f"`{app}`", f"`{native}`")
                if key in rows:
                    previous = [v.strip() for v in rows[key].split("|")[3:7]]
                    values = [old if new == "—" else new for old, new in zip(previous, values)]
                rows[key] = "| " + " | ".join([*key, *values]) + " |"
        table = ["| App run | Samsung run | 240 s signed (°C) | 240 s absolute (°C) | 480 s signed (°C) | 480 s absolute (°C) |",
                 "|---|---|---:|---:|---:|---:|", *rows.values()]
        if not rows:
            table.append("| Awaiting a matched app checkpoint | — | — | — | — | — |")
        revised = before + start + "\n" + "\n".join(table) + "\n" + finish + after
        if revised != original:
            replace_ledger(revised)


def shutter_reading(arm, variant, data, previous):
    fallback = " / ".join((data.get("shutter") or "").split()) or "—"
    if not data.get("clip"):
        return fallback
    if previous and previous.endswith(" (HAL)"):
        fallback = previous
    if variant == "samsung":
        marker = arm / "shutter-uptime"
        if not marker.is_file():
            return fallback
        shutter = float(marker.read_text().strip())
    else:
        observer = arm / (variant + "-test")
        if not observer.is_file():
            return fallback
        marker = re.search(r"^INSTRUMENTATION_RESULT: shutterElapsedMs=(\d+)$",
                           observer.read_text(encoding="utf-8"), re.M)
        if not marker:
            return fallback
        shutter = int(marker[1]) / 1000
    def pair(skin, battery):
        if all(re.fullmatch(r"\d{1,2}(?:\.\d)?", value) and float(value) > 0 for value in (skin, battery)):
            return f"{float(skin):.1f} / {float(battery):.1f} (HAL)"
        return fallback
    synchronous = arm / "synchronous-temperature.tsv"
    if synchronous.is_file():
        for line in synchronous.read_text().splitlines()[1:]:
            fields = line.split()
            if len(fields) == 6 and fields[0] == "0" and shutter-1.5 <= float(fields[1]) <= float(fields[2]) <= shutter+1.5:
                return pair(fields[5], fields[4])
    gate = arm / "pre-shutter-hal"
    if gate.is_file():
        for line in reversed(gate.read_text().splitlines()):
            fields = line.split()
            if len(fields) == 3 and 0 <= shutter-float(fields[0]) <= 1.5:
                return pair(fields[1], fields[2])
    return fallback


def update_register(completed):
    original = ledger.read_text(encoding="utf-8")
    assert original.count(begin) == original.count(end) == 1
    head, rest = original.split(begin)
    previous, tail = rest.split(end)
    # Raw traces are local and may be archived. Keep every previously recorded run.
    entries = {}
    for line in previous.splitlines():
        fields = line.split("|")
        if len(fields) >= 4 and fields[2].strip().startswith("`"):
            # Older rows had only the broadcast column. Preserve their measured fields.
            if len(fields) == 12:
                fields.insert(8, " — / — ")
            entries[fields[2].strip().strip("`")] = "|".join(fields)
    lines = [
        "| Local date | Run | Camera | Skin / battery at shutter (°C) | Saved (s) | Power (W / s) | Broadcast rise at 240 / 480 s (°C) | Verified battery sensor rise at 240 / 480 s (°C) | Preview gaps >25 ms | Movie gaps >25 ms | Result |",
        "|---|---|---|---:|---:|---:|---:|---:|---:|---:|---|",
    ]
    if completed is None:
        records = sorted((workspace / "tmp/s25-handoff").glob("heat*/summary.json"),
                         key=lambda path: (path.stat().st_mtime, path.parent.name))
    else:
        records = [completed]
    for path in records:
        data = json.loads(path.read_text(encoding="utf-8"))
        clip = data.get("clip") or {}
        variant = data.get("variant", "samsung")
        windows = data.get("windows", {})
        power = data.get("power") or windows.get("480") or windows.get("240") or windows.get("55") or {}
        previous_row = entries.get(path.parent.name)
        previous_shutter = previous_row.split("|")[4].strip() if previous_row else None
        shutter = shutter_reading(path.parent, variant, data, previous_shutter)
        preview_gaps = data.get("preview", {}).get("longPct")
        gaps = clip.get("over25ms", clip.get("intervalsOver25ms"))
        intervals = clip.get("intervals", clip.get("frames", 1) - 1)
        window = f"{power['meanW']:.3f} / {power['seconds']:g}" if power else "—"
        if not clip:
            outcome = "Excluded, no confirmed movie"
        elif data.get("stopReason") == "storageReserve":
            outcome = "Stopped at storage reserve"
        elif ((variant != "samsung" and data.get("finishedInterval") is False)
              or (data.get("requestedSeconds", 0) >= 480 and clip["seconds"] < 480)):
            outcome = "Stopped early"
        elif variant != "samsung" and data.get("finishedInterval") is None and "recording-result 0" not in data.get("status", ""):
            outcome = "Completion unverified"
        elif clip["seconds"] < 480:
            outcome = "Short measurement"
        else:
            outcome = "Sustained measurement, review required"
        duration = f"{clip['seconds']:.2f}" if clip else "—"
        preview = f"{preview_gaps:.3f}%" if preview_gaps is not None else "—"
        saved = f"{gaps:,} / {intervals:,}" if gaps is not None else "—"
        date = (previous_row.split("|")[1].strip() if previous_row
                else datetime.fromtimestamp(path.stat().st_mtime).date().isoformat())
        camera = {"regular": "DiveControl", "lab": "Depth Lab", "samsung": "Samsung"}[variant]
        checkpoint = data.get("batteryRiseDeciC", {})
        rises = " / ".join(f"{checkpoint[t] / 10:.1f}" if t in checkpoint else "—" for t in ("240", "480"))
        sensor = data.get("verifiedHalRiseDeciC")
        verified = previous_row.split("|")[8].strip() if previous_row else "— / —"
        if sensor is not None:
            verified = " / ".join(f"{sensor[t] / 10:.1f}" if t in sensor else "—" for t in ("240", "480"))
        entries[path.parent.name] = f"| {date} | `{path.parent.name}` | {camera} | {shutter} | {duration} | {window} | {rises} | {verified} | {preview} | {saved} | {outcome} |"
    lines.extend(entries.values())
    revised = head + begin + "\n" + "\n".join(lines) + "\n" + end + tail
    if original != revised:
        replace_ledger(revised)


if __name__ == "__main__":
    if sys.argv[1:2] == ["--decision"]:
        decision(*sys.argv[2:])
    elif sys.argv[1:2] == ["--comparisons"]:
        update_matched_comparisons(json.loads(Path(sys.argv[2]).read_text(encoding="utf-8")))
    elif sys.argv[1:]:
        for record in sys.argv[1:]:
            update(Path(record))
    else:
        update()
