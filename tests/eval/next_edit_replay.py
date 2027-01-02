"""Reuse all pre-release refactor cases where a named declaration is directly edited.

Only simulate the first name edit. The scorer expects a subsequent caller location,
not a final implementation: later steps can also change behavior or signatures.
"""
from collections import Counter
import json
import re

from routing_suite import cases, sources


def prepare(project, code):
    ext = {"AI": "kt", "IU": "java", "PY": "py"}[code]
    if ext == "py":
        # These repositories import data.package.module. Put the parent of data on
        # sys.path as the Python grader does, rather than mounting data as a Java module.
        idea = project / ".idea"
        module = "file://$PROJECT_DIR$/replay.iml"
        (idea / "modules.xml").write_text('<project version="4"><component name="ProjectModuleManager"><modules>'
                                         f'<module fileurl="{module}" filepath="{module[7:]}" />'
                                         '</modules></component></project>')
        (project / "replay.iml").write_text('<module type="PYTHON_MODULE" version="4">'
                                        '<component name="NewModuleRootManager"><content url="file://$MODULE_DIR$">'
                                        '<sourceFolder url="file://$MODULE_DIR$" isTestSource="false" /></content>'
                                        '<orderEntry type="sourceFolder" forTests="false" /></component></module>')
    events, answers = [], {}
    ident = re.compile(r"\b(?:def|fun|static\s+\w+)\s+(\w+)\(")
    for key, case in sorted(cases.items()):
        if not key.startswith(ext + "-") or case["split"] == "release" or case["group"] != "refactor":
            continue
        first, *other = case["edits"]
        if first["op"] != "modify" or not first["path"].startswith("data/"):
            continue
        names = ident.findall(first["before"])
        later = ident.findall(first["after"])
        if len(names) != 1 or not later:
            continue
        path = first["path"]
        text = sources[path]
        name = names[0]
        expected = set()
        if name not in later:
            assert len(later) == 1
            match = ident.search(text)
            assert match[1] == name
            offset = match.start(1)
            before, after = name, later[0]
            for change in other:
                target = change["path"]
                if change["op"] != "modify" or not target.startswith("app/"):
                    continue
                for line, value in enumerate(sources[target].splitlines(), 1):
                    if re.search(r"\b" + re.escape(name) + r"\s*\(", value):
                        expected.add(f"{target}:{line}")
            assert expected, key
        else:
            # A compatibility wrapper still exposes the original entry point.
            before, after = first["before"], first["after"]
            offset = text.index(before)
        for filename in case["sources"]:
            file = project / filename
            file.parent.mkdir(parents=True, exist_ok=True)
            assert not file.exists()
            file.write_text(sources[filename])
        answers[key] = sorted(expected)
        events.append(dict(id=key, file=path, offset=offset, before=before, after=after))
    assert len(events) == len(answers) >= 12
    (project.parent / "steps.json").write_text(json.dumps(events))
    (project.parent / "expected.json").write_text(json.dumps(answers))
    return Counter(bool(rows) for rows in answers.values())
