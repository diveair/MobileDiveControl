"""Append or refresh S25 measurement rows. Run with saved benchmark summary.json paths."""
from datetime import datetime
import json
from pathlib import Path
import sys

workspace = Path(__file__).resolve().parents[1]
ledger = workspace / "docs/performance/S25_UHD60_EXPERIMENT_REVIEW.md"
begin = "<!-- s25-run-register -->"
end = "<!-- /s25-run-register -->"


def update(completed=None):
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
        power = data.get("power") or windows.get("480") or windows.get("55") or {}
        shutter = " / ".join((data.get("shutter") or "").split()) or "—"
        preview_gaps = data.get("preview", {}).get("longPct")
        gaps = clip.get("over25ms", clip.get("intervalsOver25ms"))
        intervals = clip.get("intervals", clip.get("frames", 1) - 1)
        window = f"{power['meanW']:.3f} / {power['seconds']:g}" if power else "—"
        if not clip:
            outcome = "Excluded, no confirmed movie"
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
        previous_row = entries.get(path.parent.name)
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
        temporary = ledger.with_suffix(".md.tmp")
        temporary.write_text(revised, encoding="utf-8", newline="\n")
        temporary.replace(ledger)


if __name__ == "__main__":
    if sys.argv[1:]:
        for record in sys.argv[1:]:
            update(Path(record))
    else:
        update()
