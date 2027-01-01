"""Feed user-visible task inputs to the actual plugin JAR, omitting scores and labels."""
from pathlib import Path
import json
import subprocess
import sys
from collections import Counter

sys.path.insert(0, "scripts")
import release_eval as release


def tasks():
    for name, bank in release.BANKS.items():
        for task in bank.cases.values():
            if name == 'release' and task['split'] != 'release':
                continue
            visible = {k: task[k] for k in ('prompt', 'history', 'current', 'attachments') if k in task}
            if name == 'release':
                visible['mode'] = task['mode']
            else:
                visible['mode'] = 'ask' if task['group'] in ('locate', 'retrieval') else 'edit'
            yield name + '/' + task['id'], visible


def replay(archive, catalog):
    inputs = dict(tasks())
    request = {k: catalog[k] for k in ('base', 'catalog')} | dict(inputs=list(inputs.values()))
    raw = subprocess.check_output(["bash", "benchmarks/routing-1.0/replay.sh", str(archive)],
                                  input=json.dumps(request).encode())
    rows = list(map(json.loads, raw.splitlines()))
    if len(rows) != len(inputs):
        raise ValueError("Missing decisions")
    return dict(zip(inputs, rows))


if __name__ == "__main__":
    jar, snapshot, dest = map(Path, sys.argv[1:])
    decisions = replay(jar, json.loads(snapshot.read_bytes()))
    release.save(dest, decisions)
    print(dest, len(decisions), Counter((d['first']['model'], d['first']['effort']) for d in decisions.values()))
