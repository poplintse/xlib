"""Summarize attributed Activity Monitor footprints, never all WebKit processes.

Input is xctrace's activity-monitor-process-live XML export. The sum is NOT a
unique physical-memory measurement: shared pages may be attributed more than
once, and GPU reservations/unattributed framework services are not included.
"""
import argparse
from collections import defaultdict
import json
from pathlib import Path
import re
import xml.etree.ElementTree as ET


def summarize(root, owner="XLibReader", known_webkit_pids=frozenset()):
    schema = root.find(".//schema[@name='activity-monitor-process-live']")
    if schema is None: raise ValueError("Missing Activity Monitor live-process schema")
    columns = [col.findtext("mnemonic") for col in schema.findall("col")]
    required = ["start", "process", "responsible-process", "memory-physical-footprint"]
    if not all(key in columns for key in required): raise ValueError("Missing resource columns")
    refs = {node.attrib["id"]: node for node in root.iter() if "id" in node.attrib}

    def resolve(node):
        seen = set()
        while "ref" in node.attrib:
            ref = node.attrib["ref"]
            if ref in seen or ref not in refs: raise ValueError("Invalid xctrace reference")
            seen.add(ref);node = refs[ref]
        return node

    def process(node):
        node = resolve(node)
        if node.tag != "process": return None
        pid = node.find("pid")
        if pid is None: return None
        return (int(resolve(pid).text), node.attrib.get("fmt", "").rsplit(" (", 1)[0])

    samples = defaultdict(dict)
    per_process = {}
    skipped = 0
    for row in root.findall(".//row"):
        if len(row) != len(columns): raise ValueError("Unexpected resource row shape")
        values = dict(zip(columns,row))
        current, responsible = process(values["process"]), process(values["responsible-process"])
        known_child = current is not None and current[0] in known_webkit_pids and current[1] in ("com.apple.WebKit.WebContent","com.apple.WebKit.GPU","com.apple.WebKit.Networking")
        if current is None or (current[1] != owner and not known_child and (responsible is None or responsible[1] != owner)): continue
        memory = resolve(values["memory-physical-footprint"])
        if memory.tag == "sentinel": skipped += 1;continue
        stamp = int(resolve(values["start"]).text)
        footprint = int(memory.text)
        if footprint < 0: raise ValueError("Negative memory counter")
        pid, name = current
        category = "app" if name == owner else "web_content" if name.endswith("WebContent") else "networking" if name.endswith("Networking") else "gpu_process" if name.endswith("GPU") else "other_attributed"
        samples[stamp][pid] = (category,footprint)
        old = per_process.get(pid, {"name":name,"category":category,"peak_bytes":0})
        old["peak_bytes"] = max(old["peak_bytes"],footprint);per_process[pid] = old
    if not samples: raise ValueError("No attributed owner memory observations")
    peaks = defaultdict(int)
    for processes in samples.values():
        totals = defaultdict(int)
        for category, footprint in processes.values(): totals[category] += footprint
        totals["sum_of_attributed_footprints"] = sum(value[1] for value in processes.values())
        for category, value in totals.items(): peaks[category] = max(peaks[category],value)
    return dict(owner=owner, sample_intervals=len(samples), missing_memory_observations=skipped,
                peaks_mib={key:round(value/1_048_576,3) for key,value in sorted(peaks.items())},
                processes=[dict(pid=pid,**row) for pid,row in sorted(per_process.items())],
                limitations="Observed per-tick sums only; shared attribution may overlap. Not unique memory, GPU reservations, or unobserved peaks.")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("input",type=Path)
    parser.add_argument("--output",type=Path)
    parser.add_argument("--reader-log",type=Path,action="append",default=[],help="Host logs may explicitly identify WebContent/GPU/Networking child PIDs when responsibility is unavailable")
    args = parser.parse_args()
    children = set()
    for path in args.reader_log:
        for line in path.read_text(errors="replace").splitlines():
            if re.search(r"\bXLibReader\[\d+:",line):
                children.update(int(pid) for pid in re.findall(r"\b(?:WebContent|GPU|Networking)\[(\d+)\]",line))
    result = json.dumps(summarize(ET.parse(args.input).getroot(),known_webkit_pids=children),indent=2)+"\n"
    if args.output: args.output.write_text(result)
    print(result,end="")


if __name__ == "__main__": main()
