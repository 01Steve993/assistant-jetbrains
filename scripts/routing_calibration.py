"""Verify the bundled, anonymized routing data against the paid development matrix."""
import argparse
from decimal import Decimal
import gzip
import hashlib
import json
from pathlib import Path

import direct_calibration as direct
import routing_report


ROOT = Path(__file__).resolve().parents[1]
DEV = ROOT / "benchmarks/routing-v2/dev.json.gz"
BUNDLE = ROOT / "src/main/resources/routing-v1.json"
DEV_SHA = "924c1ac051ed988440ec10075dbe8402d7631c11436b54f0dbafb889644be998"


def resource(data):
    # Do not substitute regression, holdout, partial or automatically selected runs.
    if hashlib.sha256(data).hexdigest() != DEV_SHA:
        raise ValueError("Unreviewed development matrix")
    report = json.loads(data, parse_float=Decimal)
    proof = routing_report.evidence(report)
    if len(proof["profiles"]) != 72 or report["repeat"] != 3:
        raise ValueError("Incomplete development matrix")
    # Only aggregate results and anonymous round usage. Keep each request separate for tiered tariffs.
    entries = []
    for row in proof["profiles"]:
        if not row["usages"] or any(set(u) != {"input", "output", "cachedInput"} for u in row["usages"]):
            raise ValueError("Incomplete or unexpected usage fields")
        entries.append(json.dumps(row, separators=(",", ":"), sort_keys=True))
    header = {k: proof[k] for k in ("version", "split", "suite")}
    return (json.dumps(header)[:-1] + ', "profiles": [\n' + ",\n".join(entries) + "\n]}\n").encode()


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--write", action="store_true", help="Regenerate the resource from the pinned matrix")
    parser.add_argument("--direct-raw", type=Path, help="Optionally reproduce the direct source from the two pinned private reports")
    args = parser.parse_args()
    expected = resource(gzip.decompress(DEV.read_bytes()))
    source = direct.compact(args.direct_raw) if args.direct_raw else gzip.decompress(direct.SOURCE.read_bytes())
    measured = direct.resource(source)
    if args.write:
        BUNDLE.write_bytes(expected)
        if args.direct_raw:
            direct.SOURCE.write_bytes(gzip.compress(source, mtime=0))
        direct.BUNDLE.write_bytes(measured)
    if BUNDLE.read_bytes() != expected:
        raise SystemExit("Routing profiles differ from the approved matrix")
    if direct.BUNDLE.read_bytes() != measured or gzip.decompress(direct.SOURCE.read_bytes()) != source:
        raise SystemExit("Direct profiles differ from the approved matrix")
    print("Verified 72 profiles from 2,592 fixed development attempts", hashlib.sha256(expected).hexdigest())
    print("Verified 24 direct profiles from 864 fixed development attempts", hashlib.sha256(measured).hexdigest())
