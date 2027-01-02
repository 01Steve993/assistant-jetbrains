"""Audit CodeTwill's segmented 2027-01-02 benchmark offline. Run with Python 3.9+.

The ZIP contains scored observations and digests. This checks their consistency and
recomputes the decision criteria. It cannot recover unreported charges or re-grade
discarded model outputs. Use the SHA256SUMS file to verify the supplied archive.
"""

import json
import math
import sys
from collections import Counter, defaultdict
from decimal import ROUND_CEILING, ROUND_FLOOR
from decimal import Decimal as D
from hashlib import sha256
from pathlib import Path
from zipfile import ZipFile

MANIFESTS = {
    "excluded": "07190ecf580d8a0554c30b2576023c20d45d432dc9ee05bfac4d68fa310e4d34",
    "interrupted": "d75b69784afa2838537598548ae3aa67ef2d5493ec8ff1e5fa1f7b0f535491da",
    "segments": "3a966b700ef9607f1a003185f0bc16538b116d6908ff701a1881371eb0be064d",
}
CONTRACT = "89acb1afd6cd521fe6bc419652d7ff8fbd4041e9c2d06fbe0a4c0a4ffa2ab8d8"
FIRST = "bee89a76a6dc8d6369f6ad65a66839d640c2e0cfe8531f6f1f739e4bd9619946"
PARTIAL = "510fc9e25429c1765b76dabd529a3ce870612a8bc800636f8f0cbef43523f385"

PHASE = "35789c2ddd29cec214f139a8df39a6b484150fb1d62a1af9f6db3438bdd26045"
LAST = "ae52e2b4b76b16e15539c7312a1814143148c7539046be9cc95732b6260f3d8d"
CLOSE = "bd94fdff55d50713e6e793b545d6f7d49e3362915d66454e64d56b9850e969c8"
ONE = "edae58879ad57f895065209e7204f41efc646fd4362fed13ab39da665cd9721a"
TERMINAL = "4b136d59522f514bfae1bce22f902ba671d024869c688280327b2962dec8d71f"
UNPRICED = "f61227e7993f07958d3c8f19f96b28df565c1016d57a6add656d450d421c6733"
STOP = "4d35520a1600840b49ac8d6f08794d1c2ddd4ee94685ffb74d637cc874eaf2c6"


def hashof(data):
    return sha256(data).hexdigest()


def cents_left(value):
    return value.quantize(D(".00000001"), rounding=ROUND_FLOOR)


def digest_keys(keys):
    return hashof("\n".join(sorted(keys)).encode())


def per_piece(d, lock, folder, n, allowance, kept, failed_start=False, single_gap=False):
    """Verify one physical segment and count only newly dispatched requests."""
    srv = lock["blocks"][n]["backend"]
    assert d["manifest"] == MANIFESTS[folder]
    assert (d["backend"], d["comparisonTrial"]) == (srv, lock["blocks"][n]["trial"])
    assert (
        d["mode"] == "live" and d["split"] == "release" and d["suite"] == "routing" and d["currency"] == "USD"
    )
    assert d["budget"] == allowance and d["maxRounds"] == 6 and d["parallel"] == 4
    assert (
        d["ide"] == lock["environment"]["ide"]
        and d["protocol"] == lock["protocol"]
        and d["suiteVersion"] == lock["suiteVersion"]
    )
    assert all(d[k] == lock["artifact"][k] for k in ["zipSha256", "pluginSha256"])
    assert (
        d["planned"] == [t["id"] for t in lock["tasks"]] and d["catalog"] == lock["candidates"][srv]["catalog"]
    )
    assert d["base"] == lock["candidates"][srv]["base"] and d["evidenceVersion"] == "bundled"
    assert d.get("segmentSkipSha256") == (digest_keys(kept) if kept else None)
    tasks = {t["id"]: t for t in lock["tasks"]}
    fixed, auto = d["runs"]
    assert [fixed["strategy"], auto["strategy"]] == ["fixed", "adaptive"]
    assert [fixed["model"], fixed["effort"]] == lock["fixed"][srv]
    candidates = {m["id"]: m for m in d["catalog"]}
    seen = set()
    complete = {}
    switched = {}
    branches = {}
    missing = {}
    money = D(0)
    debit = D(0)
    reserved = D(0)
    billable = 0
    for arm, rows in enumerate((fixed["cases"], auto["cases"], d["branches"])):
        for c in rows:
            key = str(arm) + " 1 " + c["id"]
            assert key not in seen and key not in kept and c["trial"] == 1
            seen.add(key)
            assert all(c[k] == tasks[c["id"]][k] for k in ["risk", "group", "language"])
            assert (
                type(c["passed"]) is bool
                and c["passed"] == (not c.get("reason"))
                and c.get("reason") != "pending_tests"
            )
            m = c["metrics"]
            assert m["routed"] == (arm != 0)
            ts = m["traces"]
            reused = c.get("proof", {}).get("reused", 0)
            assert 0 <= reused < len(ts) and (arm == 2) == bool(reused)
            assert m["rounds"] == len(ts) <= 6 and len(c["requestDigests"]) == len(ts) - reused
            amounts = []
            unpriced = False
            for ix, t in enumerate(ts):
                assert t["model"] in candidates
                model = candidates[t["model"]]
                rates = model["rates"]
                if arm == 0:
                    assert (t["model"], t["effort"].lower()) == (fixed["model"], fixed["effort"])
                if arm == 1 and ts[0]["model"] != t["model"]:
                    assert m["risk"] == "HIGH"
                changed = ix > 0 and ts[ix - 1]["model"] != t["model"]
                assert bool(t.get("upgrade")) == changed
                if changed:
                    assert arm == 1 and ix >= 2 and c["id"] not in switched
                    assert ts[ix - 1].get("issue") == t["upgrade"] and any(
                        v.get("upgradeEligible") for v in ts[:ix]
                    )
                    switched[c["id"]] = (c, ix)
                billable += int(ix >= reused)
                charge = t.get("charge")
                if charge is None:
                    assert not c["passed"] and not t["finished"] and ix == len(ts) - 1 and m.get("cost") is None
                    if failed_start:
                        assert srv == "deepseek" and n == 1 and ix == 0 and t["kind"] == "INITIAL"
                        assert not t.get("issue") and not t.get("usage") and m["outcome"] == "request_error"
                        assert t["durationMs"] < 500 and c["reason"] == "service_problem"
                        issue = "UNPRICED_REQUEST_ERROR"
                    else:
                        issue = t["issue"]
                        assert issue in ("STREAM_ERROR", "STREAM_INCOMPLETE")
                    assert d.get("stopReason") and ix >= reused
                    context = model.get("context") or 1048576
                    if single_gap:
                        assert (
                            n == 2 and ix == 0 and t["model"] == "deepseek-v4-pro" and t["outputLimit"] == 16384
                        )
                        assert c["requestDigests"] == [
                            "870f0c4864537ea343c8ba9d7ab0d331d3fb6fe80c179a1117b54767fac112d7"
                        ]
                        context = 131072
                    upper = (rates["input"] * context + rates["output"] * t["outputLimit"]) / D(1000000)
                    reserved += upper.quantize(D(".001"), rounding=ROUND_CEILING)
                    missing[key] = issue
                    unpriced = True
                    continue
                assert charge["currency"] == "USD" and charge["amount"] >= 0
                if srv == "openrouter":
                    assert charge["source"] == "reported"
                else:
                    assert charge["source"] == "reference"
                    u = t["usage"]
                    hit = u["cachedInput"] if u["input"] else 0
                    assert 0 <= hit <= u["input"] and u["output"] >= 0 and not u.get("cacheWrite")
                    cost = (
                        (u["input"] - hit) * rates["input"]
                        + hit * rates["cachedInput"]
                        + u["output"] * rates["output"]
                    ) / D(1000000)
                    assert charge["amount"] == cost
                amounts.append(charge["amount"])
            amount = sum(amounts[reused:], D(0))
            money += amount
            if unpriced:
                debit += amount
                continue
            assert m["cost"] == sum(amounts)
            if arm == 2:
                orig, pos = switched[c["id"]]
                assert pos == reused and orig["proof"]["digests"][:pos] == c["proof"]["digests"][:pos]
                for x, y in zip(orig["metrics"]["traces"][:pos], ts[:pos]):
                    assert all(
                        x.get(k) == y.get(k)
                        for k in ("model", "effort", "charge", "usage", "issue", "finished", "outputLimit")
                    )
                assert c["id"] not in branches
                branches[c["id"]] = c
            else:
                complete[key] = c
    if failed_start:
        assert d.get("knownSpend") is None and not complete and len(missing) == billable == 4
        assert d["stopReason"] == "cost_unknown" and reserved == D("2.900")
    elif single_gap:
        assert "knownSpend" not in d and not complete and len(missing) == billable == 1
        assert d["stopReason"] == "cost_unknown" and reserved == D(".119") and not money
    else:
        assert money == d["knownSpend"] and money <= allowance
    assert set(switched) == set(branches)
    if not missing:
        assert not d.get("stopReason") and len(kept) + len(complete) == 144
    return complete, branches, money, debit, reserved, billable, missing


def outcome_proof(c, expected):
    if not c["passed"]:
        return
    k = c["id"]
    if k not in expected:
        assert c["group"] not in ["qa", "retrieval"]
        assert c["checks"] == dict(behavior=True, missed=[])
        return
    checks = c["checks"]
    assert c["group"] in ["qa", "retrieval"]
    assert checks["citations"] is True and c["sourceCoverage"] == 1
    lines = c["coveredLines"]
    assert lines == sorted(set(lines)) and len(lines) == expected[k]["count"]
    assert digest_keys(lines) == expected[k]["digest"]
    if c["group"] == "qa":
        assert checks["array"] is True and checks["values"] is True


def audit(read, listing, partial=False):
    if not __debug__:
        raise ValueError("Run without -O to enable integrity checks.")

    def load(name):
        return json.loads(read(name), parse_float=D)

    def get_manifest(name):
        raw = read(name + "/manifest.json")
        assert hashof(raw) == MANIFESTS[name] and load(name + "/started.json")["manifest"] == MANIFESTS[name]
        return load(name + "/manifest.json")

    old, start, lock = [get_manifest(s) for s in MANIFESTS]
    for prior in old, start:
        assert {k for k in prior if prior[k] != lock[k]} == {
            "budgetUSD",
            "campaign",
            "tools",
            "suiteVersion",
            "protocol",
        }
        assert [k for k in prior["tools"] if prior["tools"][k] != lock["tools"][k]] == [
            "tests/eval/Evaluation.kt"
        ]
    assert hashof(read("excluded/00.json")) == FIRST == load("excluded/00.receipt.json")["digest"]
    assert hashof(read("interrupted/00.json")) == PARTIAL
    assert hashof(read("segments/segments.json")) == CONTRACT == load("segments/started.json")["contract"]
    assert (
        load("excluded/stopped.json")["completed"] == 1 and load("interrupted/stopped.json")["completed"] == 0
    )
    excluded, _, prior, _, hold, requests, _ = per_piece(
        load("excluded/00.json"), old, "excluded", 0, D(10), {}
    )
    assert len(excluded) == 144 and hold == 0 and requests == 242 and prior == D(".522606658")
    initial, _, known, err, hold, current, gaps = per_piece(
        load("interrupted/00.json"), start, "interrupted", 0, cents_left(10 - prior), {}
    )
    assert len(initial) == 40 and sum(1 for row in initial.values() if not row["passed"]) == 1
    assert current == 61 and err == 0 and hold == D(".725") and known == D(".129502242")
    assert gaps == {"0 1 kt-dsl-escape": "STREAM_ERROR"}
    assert D(lock["budgetUSD"]) == cents_left(10 - prior - hold - known) == D("8.62289110")
    spec = load("segments/segments.json")
    assert sorted(initial) == spec["priorCompleted"] and not spec["strictAcceptance"]
    # Assemble the nine logical comparisons, keeping the 40 scored rows from the first stop.
    attempts = [dict(initial)] + [{} for _ in range(8)]
    branches = [{} for _ in range(9)]
    amounts = known
    bills = prior + known
    missing = len(gaps)
    assert hashof(read("segments/stopped.json")) == STOP and not load("segments/stopped.json")["hasSummary"]
    assert hashof(read("resume/contract.json")) == PHASE
    plan = load("resume/contract.json")
    assert plan["manifest"] == MANIFESTS["segments"] and not plan["strictAcceptance"]
    assert plan["schedule"] == [6, 7, 8, 3, 4, 5, 1, 2]
    receipt_paths = sorted(
        (k for k in listing if k.endswith(".receipt.json") and "/piece-" in k), key=lambda k: k.split("/")[-1]
    )
    assert len(receipt_paths) == sum("/piece-" in k and not k.endswith(".receipt.json") for k in listing)
    assert hashof(read("complete/contract.json")) == LAST
    agreement = load("complete/contract.json")
    assert agreement["manifest"] == MANIFESTS["segments"] and agreement["previous"] == PHASE
    assert agreement["priorRecords"] == {
        k.split("/")[-1]: hashof(read(k)) for k in listing if k.startswith("resume/")
    }
    correction = agreement["correction"]
    assert correction["affectedFile"] == UNPRICED and correction["quoteHash"] == hashof(
        read("replay/quotes.json")
    )
    assert correction["inputCeiling"] == 131072 and correction["outputCeiling"] == 16384
    assert correction["unpricedRequests"] == 4 and not correction["usageKnown"]
    assert correction["previousUSD"] == "2.900" and correction["revisedUSD"] == "0.476"
    assert correction["releaseUSD"] == "2.424" and correction["separateUnchangedStreamErrorHoldUSD"] == "1.450"
    assert hashof(read("close/contract.json")) == CLOSE
    closing = load("close/contract.json")
    assert closing["manifest"] == MANIFESTS["segments"] and closing["previous"] == LAST
    assert closing["priorRecords"] == {
        k.split("/")[-1]: hashof(read(k)) for k in listing if k.startswith("complete/")
    }
    pending = closing["pendingLast"]
    assert pending == "0 1 kt-dsl-escape" and not closing["strictAcceptance"]
    margin = closing["correction"]
    assert not margin["usageKnown"] and margin["unpricedRequests"] == 2
    assert margin["quoteHash"] == correction["quoteHash"] and margin["previousUSD"] == "1.450"
    assert margin["inputCeiling"] == 131072 and margin["outputCeiling"] == 16384
    assert margin["revisedUSD"] == "0.238" and margin["releaseUSD"] == "1.212"
    assert hashof(read("one/contract.json")) == ONE
    last = load("one/contract.json")
    assert (
        last["ungraded"] == [pending]
        and last["manifest"] == MANIFESTS["segments"]
        and last["previous"] == CLOSE
    )
    assert last["priorRecords"] == {
        k.split("/")[-1]: hashof(read(k)) for k in listing if k.startswith("close/")
    }
    assert hashof(read("terminal/contract.json")) == TERMINAL
    end = load("terminal/contract.json")
    assert end["manifest"] == MANIFESTS["segments"] and end["previous"] == ONE and end["ungraded"] == [pending]
    assert end["priorRecords"] == {k.split("/")[-1]: hashof(read(k)) for k in listing if k.startswith("one/")}
    # Receipt 2 records an original failed launch. Later segments run independently by provider.
    for seq, rec_path in enumerate(receipt_paths):
        ix = next(i for i in (range(9) if seq <= 2 else plan["schedule"]) if len(attempts[i]) < 144)
        name = "piece-" + str(seq).zfill(2)
        folder = (
            "resume/"
            if seq < 8
            else "complete/"
            if seq < 12
            else "close/"
            if seq < 14
            else "one/"
            if seq == 14
            else "terminal/"
        )
        base = ("segments/" if seq <= 2 else folder) + name
        receipt = load(rec_path)
        assert (
            rec_path
            == ("segments/" if seq < 2 else "terminal/" if seq == 14 else "accounted/" if seq == 15 else folder)
            + name
            + ".receipt.json"
            and receipt["block"] == ix
        )
        assert receipt["fingerprint"] == MANIFESTS["segments"]
        assert (receipt["backend"], receipt["trial"]) == (
            lock["blocks"][ix]["backend"],
            lock["blocks"][ix]["trial"],
        )
        raw = read(base + ".json")
        if seq == 2:
            assert hashof(raw) == UNPRICED == plan["rawError"] and hashof(read(rec_path)) == plan["evidence"]
        if seq == 3:
            assert (
                bills == D(plan["knownUSD"])
                and hold == D(plan["heldUSD"])
                and D(10) - bills - hold == D(plan["availableUSD"])
            )
        started = folder + "started-" + str(seq).zfill(2) + ".json"
        if started in listing:
            phase = load(started)
            assert phase["manifest"] == MANIFESTS["segments"] and phase["contract"] == (
                PHASE
                if seq < 8
                else LAST
                if seq < 12
                else CLOSE
                if seq < 14
                else ONE
                if seq == 14
                else TERMINAL
            )
            assert (
                sum(map(len, attempts)) == phase["accepted"]
                and D(phase["availableUSD"]) == D(10) - bills - hold
            )
        # Skip only completed slots and one explicitly deferred job. It must be attempted on its own.
        deferred = set()
        if 12 <= seq < 14:
            assert ix == 2 and pending not in attempts[ix]
            if len(attempts[ix]) < 143:
                deferred.add(pending)
            assert receipt["deferred"] == sorted(deferred)
        if seq >= 14:
            assert ix == 2 and len(attempts[ix]) == 143 and pending not in attempts[ix]
        kept = set(attempts[ix]) | deferred
        assert hashof(raw) == receipt["digest"] and receipt["skipped"] == sorted(kept)
        available = cents_left(10 - bills - hold)
        assert D(receipt["preflightUSD"]) == available
        valid, extra, paid, error, reserve, req, bad = per_piece(
            load(base + ".json"), lock, "segments", ix, available, kept, seq == 2, seq >= 14
        )
        if seq == 15:
            # The evaluator halted. Retain this confirmed client failure as an end-to-end outcome.
            assert hashof(raw) == "3c0ac3c03fcc1b13ed56b181b60aa0ff5cf63e4b576019e0194a0f80ad360de5"
            assert (
                hashof(read("terminal/diagnostic.json"))
                == "d2e92fb8e407e9ebdf0ae20cda51901fb81d03e14dcf4299d4f457ca37b2859e"
            )
            assert load("terminal/diagnostic.json") == {"categories": ["frame_limit"], "report": hashof(raw)}
            assert not receipt["scoredByGrader"] and bad == {pending: "STREAM_ERROR"} and not valid
            (failed,) = load(base + ".json")["runs"][0]["cases"]
            assert (
                not failed["passed"]
                and failed["reason"] == "service_problem"
                and "cost" not in failed["metrics"]
            )
            valid[pending] = failed
        assert (
            len(valid) == receipt["accepted"]
            and req == receipt["requests"]
            and len(extra) == receipt["branches"]
        )
        assert D(receipt["heldUSD"]) == reserve
        if seq in (2, 14, 15):
            assert receipt["observedUSD"] is None and receipt["interruptedKnownUSD"] is None
        else:
            assert D(receipt["observedUSD"]) == paid and D(receipt["interruptedKnownUSD"]) == error
        assert sum((D(row["holdUSD"]) for row in receipt["interrupted"]), D(0)) == reserve
        assert bad == {row["index"]: row["issue"] for row in receipt["interrupted"]}
        assert set(extra).isdisjoint(branches[ix]) and set(valid).isdisjoint(attempts[ix])
        attempts[ix].update(valid)
        branches[ix].update(extra)
        ids = {str(i) + " 1 " + t["id"] for i in (0, 1) for t in lock["tasks"]}
        assert set(receipt["missing"]) == ids - set(attempts[ix]) - deferred
        hold += reserve
        bills += paid
        amounts += paid - error
        current += req
        missing += len(bad)
        assert hold + bills <= 10
        if seq == 7:
            # After 934 scored rows, a local replay bounded the four immediate errors more tightly.
            assert sum(map(len, attempts)) == agreement["previousGraded"] == 934
            assert hold == D("4.350") and missing == agreement["previousUnknown"] == 6
            assert D(agreement["previousKnownUSD"]) == bills
            hold -= D(correction["releaseUSD"])
            assert (
                D(agreement["heldUSD"]) == hold == D("1.926")
                and D(agreement["dispatchUSD"]) == D("10") - hold - bills
            )
        if seq == 11:
            assert sum(map(len, attempts)) == closing["previousGraded"] == 1220
            assert missing == closing["previousUnknown"] == 8 and hold == D("3.376")
            assert D(closing["previousKnownUSD"]) == bills
            assert all(attempts[i][pending]["requestDigests"][0] == margin["requestDigest"] for i in (0, 1))
            assert all(
                attempts[i][pending]["metrics"]["traces"][0]["usage"]["input"] == margin["originalInput"] == 983
                for i in (0, 1)
            )
            for offset, digest in enumerate(margin["affectedFiles"], 10):
                path = f"complete/piece-{offset}.json"
                assert digest == hashof(read(path))
                (row,) = [x for x in load(path)["runs"][0]["cases"] if x["id"] == "kt-dsl-escape"]
                assert row["requestDigests"] == [margin["requestDigest"]]
                (trace,) = row["metrics"]["traces"]
                assert (
                    trace["issue"] == "STREAM_ERROR"
                    and trace["outputLimit"] == 16384
                    and trace["model"] == "deepseek-v4-pro"
                )
                assert not trace["finished"] and "usage" not in trace and "charge" not in trace
            hold -= D(margin["releaseUSD"])
            assert (
                D(closing["heldUSD"]) == hold == D("2.164") and D(closing["dispatchUSD"]) == 10 - bills - hold
            )
        if seq == 13:
            assert (
                sum(map(len, attempts)) == last["previousGraded"] == 1295
                and missing == last["previousUnknown"] == 9
            )
            assert D(last["previousKnownUSD"]) == bills and D(last["heldUSD"]) == hold == D("2.889")
            assert D(last["dispatchUSD"]) == 10 - bills - hold and D(last["limitUSD"]) == 10
            assert bad == {pending: "STREAM_ERROR"} and paid == error == D(".000568172")
        if seq == 14:
            assert (
                sum(map(len, attempts)) == end["previousGraded"] == 1295
                and missing == end["previousUnknown"] == 10
            )
            assert D(end["previousKnownUSD"]) == bills and D(end["heldUSD"]) == hold == D("3.008")
            assert D(end["dispatchUSD"]) == 10 - bills - hold and D(end["limitUSD"]) == 10
            assert bad == {pending: "STREAM_ERROR"} and not valid
    assert (
        hashof(read("replay/quotes.json")) == "aaa636f33a39d29c552e37cebec1fb38e74564cefe552c856b0b25496d0ed0e7"
    )
    assert (
        hashof(read("replay/probe.patch")) == "afcd8df30429dddcdab827f46e08ac2c6b8fb13e05b3af2a2d89e236d3480d6f"
    )
    assert (
        hashof(read("audit/required-lines.json"))
        == "5e49943b09ead92efbe44854086a8703de45018accfed0488391f95af9fbc87c"
    )
    assert hashof(read("audit/corrected.json")) == spec["parities"]
    assert (
        hashof(read("audit/original.json"))
        == "085039b92e244df5716889ade1169e575dc9d5887e7c741eb18e4cd9874db009"
    )
    before = load("audit/original.json")
    forecast = load("audit/corrected.json")
    for service, prior_count in [("deepseek", 28), ("openai", 31), ("openrouter", 0)]:
        assert set(forecast[service]) == set(before[service]) == {v["id"] for v in lock["tasks"]}
        assert sum(not t["sameUpgrades"] for t in before[service].values()) == prior_count
        for k, expected_route in forecast[service].items():
            assert all(
                expected_route[v] == before[service][k][v]
                for v in ("first", "effort", "risk", "kind", "backups")
            )
            assert all(expected_route[v] is True for v in ("sameFirst", "sameRisk", "sameUpgrades"))
            assert expected_route["runner"] == expected_route["backups"]
    for i, group in enumerate(attempts):
        for slot, row in group.items():
            if not slot.startswith("1 "):
                continue
            choice = forecast[lock["blocks"][i]["backend"]][row["id"]]
            m = row["metrics"]
            t = m["traces"][0]
            assert [t["model"], t["effort"], m["risk"], m["kind"]] == [
                choice[k] for k in ("first", "effort", "risk", "kind")
            ]
            eligible = next((n for n, v in enumerate(m["traces"], 1) if v.get("upgradeEligible")), None)
            assert row["proof"].get("first") == eligible
            for trace in m["traces"]:
                if trace.get("upgradeEligible"):
                    assert trace["issue"] in choice["backups"] and m["risk"] == "HIGH"
                if trace.get("upgrade"):
                    assert choice["backups"][trace["upgrade"]] == trace["model"]
    expected = load("audit/required-lines.json")
    assert set(expected) == {x["id"] for x in lock["tasks"] if x["group"] in ["qa", "retrieval"]}
    for armset in [attempts, branches]:
        for section in armset:
            for c in section.values():
                outcome_proof(c, expected)
    replay = load("replay/quotes.json")
    originals = ["interrupted/00.json", "segments/piece-01.json", "segments/piece-02.json"]
    assert len(replay) == len(set((e["segment"], e["arm"], e["id"]) for e in replay)) == 6
    for quote in replay:
        report = load(originals[quote["segment"]])
        (row,) = [c for c in report["runs"][quote["arm"]]["cases"] if c["id"] == quote["id"]]
        (t,) = row["metrics"]["traces"]
        assert row["requestDigests"] == [quote["requestDigest"]] and "charge" not in t and not t["finished"]
        assert quote["maxOutput"] == t["outputLimit"] == 16384
        prices = next(m["rates"] for m in report["catalog"] if m["id"] == t["model"])
        assert D(quote["quoteUSD"]) == (
            quote["budgetInput"] * prices["input"] + quote["maxOutput"] * prices["output"]
        ) / D(1000000)
    assert sum(D(e["quoteUSD"]) for e in replay) == D(".21121848")
    (first_quote,) = [q for q in replay if q["segment"] == 0]
    assert margin["requestDigest"] == first_quote["requestDigest"]
    assert first_quote["budgetInput"] == margin["offlineBytes"] == 4212
    assert margin["offlineBytes"] * 31 <= margin["inputCeiling"]
    selected = [e for e in replay if e["segment"] == 2]
    assert len(selected) == 4 and max(q["budgetInput"] for q in selected) * 27 <= correction["inputCeiling"]
    assert sum(D(e["quoteUSD"]) for e in selected) == D(correction["quoteUSD"])
    reserve = (D(".66") * correction["inputCeiling"] + D("1.98") * correction["outputCeiling"]) / D(1_000_000)
    assert reserve.quantize(D(".001"), rounding=ROUND_CEILING) * 4 == D(correction["revisedUSD"])
    assert reserve.quantize(D(".001"), rounding=ROUND_CEILING) * 2 == D(margin["revisedUSD"])
    print(
        "Verified records",
        sum(map(len, attempts)),
        "known USD",
        bills,
        "unpriced",
        missing,
        "held USD",
        hold,
        "free USD",
        10 - hold - bills,
    )
    if partial:
        return attempts, branches
    assert all(len(group) == 144 for group in attempts)
    # A first-turn digest is computed before transmission. It covers the ordered messages, not wire headers.
    assert (
        hashof(read("replay/initial.json"))
        == "3344c1a8fa16efefd85498b64a097c62286e1e13db9ff1c830a7bb5480bb6442"
    )
    assert (
        hashof(read("replay/initial.patch"))
        == "904bc73a8071bb94fc2499b732dbc05332126eee3cf32e783c27c6a6fd2f026d"
    )
    variants = load("replay/initial.json")
    assert set(variants) == {t["id"] for t in lock["tasks"]}
    assert (
        hashof(read("replay/order.json")) == "162563b76750e4d4d046be457d4c7849c5f8e00256bb8652925ea9c1807a95c4"
    )
    reordered = load("replay/order.json")
    assert set(reordered) == {"kt-token-fallback", "kt-receiver-clash", "java-nested-codec"}
    for key, record in reordered.items():
        assert record["bodySorted"] == variants[key]["bodySorted"] and record["body"] != variants[key]["body"]
    pairs = Counter()
    for group, b in zip(attempts, lock["blocks"]):
        for key, variants_for_task in variants.items():
            fixed = group["0 1 " + key]
            auto = group["1 1 " + key]
            x, y = fixed["requestDigests"][0], auto["requestDigests"][0]
            options = [variants_for_task] + ([reordered[key]] if key in reordered else [])
            assert any(x == v["codex_base" if b["backend"] == "openai" else "base"] for v in options)
            if x != y:
                assert b["backend"] == "openai"
                assert auto["metrics"]["traces"][0]["model"] == "gpt-5.4-mini"
                assert (x, y) == (variants_for_task["codex_base"], variants_for_task["base"])
            pairs[b["backend"], x == y] += 1
    assert pairs == {
        ("deepseek", True): 216,
        ("openrouter", True): 216,
        ("openai", True): 93,
        ("openai", False): 123,
    }
    phases = [
        "resume/started-03.json",
        "complete/started-08.json",
        "close/started-12.json",
        "one/started-14.json",
        "terminal/started-15.json",
    ]
    stops = [load(n.replace("started-", "stopped-")) for n in phases]
    assert all(not s["hasSummary"] for s in stops) and len(receipt_paths) == 16
    data = load("accounted/summary.json")
    assert data["missingCost"] == dict(
        service="deepseek", trial=3, arm="fixed", id="kt-dsl-escape", error="frame_limit", reportedUSD=None
    )
    assert data["progress"]["gradedWithCost"] == 1295 and data["progress"]["unpricedClientFailures"] == 1
    assert missing == 11 and hold == D("3.127") and bills == D("6.804464081216")
    assert data["manifest"] == MANIFESTS["segments"]
    assert (
        data["mode"] == "segmented-live"
        and data["logicalAttempts"] == 1296
        and not data["officialContinuousAcceptance"]
    )
    assert data["reusedCompleted"] == 40 and data["reusedHistorical"] == 0
    sums = data["accounting"]
    assert D(sums["secondReserveReleaseUSD"]) == D("1.212")
    assert D(sums["interruptedKnownUSD"]) == D(".000568172")
    assert D(sums["reserveReleaseUSD"]) == D("2.424") and D(sums["priorCeilingUSD"]) == D("4.350")
    assert D(sums["studyUSD"]) == amounts and D(sums["totalKnownUSD"]) == bills and D(sums["heldUSD"]) == hold
    assert D(sums["availableUSD"]) == 10 - hold - bills and data["progress"]["unknown"] == missing
    assert data["progress"]["attemptedRequestsAfterInterruption"] == current - 61
    assert data["progress"]["accepted"] == 1296 and data["progress"]["blocksComplete"] == 9
    # Derive the per-service results independently from 216 observations per arm.
    graded_usd = D(0)
    graded_requests = 0
    for service in ("deepseek", "openai", "openrouter"):
        indexes = [i for i, b in enumerate(lock["blocks"]) if b["backend"] == service]
        assert len(indexes) == 3
        f = data["families"][service]
        ratios = []
        times = []
        scores = []
        total = D(0)
        extra = D(0)
        for arm, tag in enumerate(("fixed", "auto")):
            rows = [c for index in indexes for k, c in attempts[index].items() if k.startswith(str(arm) + " ")]
            assert len(rows) == 216 and set(Counter(c["id"] for c in rows).values()) == {3}
            ref = f[tag]
            times.append(sorted(c["metrics"]["durationMs"] for c in rows)[math.ceil(0.95 * 216) - 1])
            assert ref["latency"]["total"] == times[-1]
            taskscores = []
            for key in ["overall", "high"]:
                sample = [r for r in rows if key == "overall" or r["risk"] == "high"]
                score = ref[key]
                wins = defaultdict(int)
                for row in sample:
                    wins[row["id"]] += int(row["passed"])
                results = [
                    sum(wins.values()),
                    sum(n >= 2 for n in wins.values()),
                    sum(n == 3 for n in wins.values()),
                ]
                assert results == [score[k] for k in ("passed", "majority", "stable")]
                assert (
                    score["tasks"] == len(wins)
                    and score["attempts"] == len(sample)
                    and score["never"] == list(wins.values()).count(0)
                )
                taskscores += results
                costs = [r["metrics"].get("cost") for r in sample]
                subtotal = sum(v for v in costs if v is not None)
                if None in costs:
                    assert service == "deepseek" and arm == 0 and costs.count(None) == 1
                    assert score["costUSD"] is None and score["costPerSuccess"] is None
                    if key == "overall":
                        assert D(ref["knownUSD"]) == subtotal
                        ratios.append(subtotal / results[0])
                        total += subtotal
                    continue
                assert abs(subtotal - score["costUSD"]) < D("1e-12")
                if key == "overall":
                    assert results[0] > 0 and abs(score["costPerSuccess"] - subtotal / results[0]) < D("1e-12")
                    ratios.append(subtotal / results[0])
                    total += subtotal
            scores.append(taskscores)
            req = sum(r["metrics"]["rounds"] for r in rows)
            assert req == ref["requests"]
            graded_requests += req
        switches = f["switches"]
        rescued = lost = shared = after = 0
        switchUSD = D(0)
        for ix in indexes:
            for key, c in branches[ix].items():
                orig = attempts[ix]["1 1 " + key]
                n = c["proof"]["reused"]
                extra += sum(t["charge"]["amount"] for t in c["metrics"]["traces"][n:])
                switchUSD += sum(t["charge"]["amount"] for t in orig["metrics"]["traces"][n:])
                rescued += int(orig["passed"] and not c["passed"])
                lost += int(c["passed"] and not orig["passed"])
                shared += n
                after += c["metrics"]["rounds"] - n
        assert switches["attempts"] == sum(len(branches[i]) for i in indexes)
        assert (switches["rescued"] or 0) == rescued and (switches["lost"] or 0) == lost
        assert (switches["reusedRequests"] or 0) == shared and switches["additionalRequests"] == after
        assert extra == D(switches["keepSuffixUSD"] or 0) and switchUSD == D(switches["switchSuffixUSD"] or 0)
        assert total + extra == D(f["knownStudyUSD"])
        matched = f["matchedCost"]
        paired = [
            (attempts[i][k], attempts[i]["1" + k[1:]])
            for i in indexes
            for k in attempts[i]
            if k.startswith("0 ") and "cost" in attempts[i][k]["metrics"]
        ]
        assert len(paired) == matched["pairs"] == (215 if service == "deepseek" else 216)
        unit = []
        for side, tag in enumerate(("fixed", "auto")):
            charge = sum(row[side]["metrics"]["cost"] for row in paired)
            hits = sum(row[side]["passed"] for row in paired)
            assert charge == D(matched[tag]["knownUSD"]) and hits == matched[tag]["passed"]
            unit.append(charge / hits)
        assert abs(1 - unit[1] / unit[0] - D(matched["savingsFraction"])) < D("1e-16")
        graded_usd += total + extra
        graded_requests += after
        quality = all(auto >= fixed for fixed, auto in zip(*scores))
        delay = times[1] * 5 <= times[0] * 6
        savings = 1 - ratios[1] / ratios[0]
        gate = f["measuredGate"]
        assert gate["quality"] == quality and gate["latency"] == delay
        if service == "deepseek":
            assert gate["preservesAndSaves"] is None and gate["savingsFraction"] is None
            assert f["settledUSD"] is None and abs(D(f["savingsLowerBound"]) - savings) < D("1e-12")
        else:
            assert D(f["settledUSD"]) == total + extra
            assert abs(gate["savingsFraction"] - savings) < D("1e-12")
            assert gate["preservesAndSaves"] == (quality and delay and savings >= D(".10"))
        print(
            service,
            "fixed",
            scores[0],
            "auto",
            scores[1],
            "switches",
            switches["attempts"],
            "USD",
            total + extra,
            "measured gate",
            gate["preservesAndSaves"],
        )
    assert graded_usd == amounts and graded_requests == data["studyRequests"]
    print(
        "Verified 1295 priced attempts and one unpriced client failure. Study requests",
        graded_requests,
        "all requests including earlier runs",
        requests + current,
        "known study USD",
        amounts,
    )
    return attempts, branches


if __name__ == "__main__":
    source = Path(sys.argv[1]) if len(sys.argv) > 1 else Path(__file__).with_name("evidence.zip")
    with ZipFile(source) as bundle:
        names = bundle.namelist()
        assert len(names) == len(set(names))
        audit(bundle.read, names)
