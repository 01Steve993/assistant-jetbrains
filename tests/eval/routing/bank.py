"""Fixture authoring helpers for independent sets of small repositories."""
import json
from textwrap import dedent, indent

cases = {}
sources = {}
oracles = {}
repos = {
    "py": ("orchard", "skylark", "willow", "alpine", "grove", "lagoon"),
    "kt": ("quartz", "cedar", "ripple", "birch", "horizon", "slate"),
    "java": ("bayview", "minnow", "harbor", "oasis", "jetty", "dune"),
}
# Order within each split is explicit. The first row plus six additional dev rows form the pilot.
risks = {
    "qa": "LMLM", "retrieval": "MHLM", "fix": "HLMH",
    "refactor": "HMHH", "style": "LLMH", "recovery": "MHLL",
}
extra = {"java": ("qa", "retrieval"), "kt": ("fix", "refactor"), "py": ("style", "recovery")}


def modify(path, old, new):
    assert sources[path].count(old) == 1, (path, old)
    return dict(op="modify", path=path, before=old, after=new)


def literal(lang, value):
    if lang == "kt" and isinstance(value, list):
        element = "String" if value and isinstance(value[0], str) else "Int"
        return f"listOf<{element}>(" + ", ".join(json.dumps(v, ensure_ascii=False) for v in value) + ")"
    return repr(value) if lang == "py" else json.dumps(value, ensure_ascii=False)


def assertions(lang, callee, probes):
    return "\n".join(f"eq({callee}({args}), {literal(lang, value)})" + (";" if lang == "java" else "")
                     for args, value in probes)


class Case:
    def __init__(self, lang, group, slot, family, symbol):
        self.lang = lang
        self.key = f"{lang}-{family}"
        assert self.key not in cases and 0 <= slot < 24
        repo = repos[lang][slot // 4]
        self.pkg = repo + "." + family.replace("-", "")
        self.files = []
        self.task = dict(id=self.key, group=group, symbol=symbol, sources=self.files, citations=[], family=family,
                         repo=repo, language={"py": "python", "kt": "kotlin", "java": "java"}[lang],
                         pilot=slot == 0 or (slot == 1 and group in extra[lang]),
                         risk="high" if slot >= 20 else {"L": "low", "M": "medium", "H": "high"}[risks[group][slot % 4]],
                         split=("dev", "holdout", "blind", "fresh", "challenge", "paired")[slot // 4])

    def source(self, module, stem, code):
        path = f"{module}/{self.pkg.replace('.', '/')}/{stem}.{self.lang}"
        assert path not in sources, path
        header = "" if self.lang == "py" else f"package {module}.{self.pkg}" + (";\n\n" if self.lang == "java" else "\n\n")
        sources[path] = header + dedent(code).strip() + "\n"
        self.files.append(path)
        return path

    def method(self, name, signature, body, module="app", imports=""):
        """Make one public entry point, returning its source path and callable name."""
        stem = name if self.lang == "py" else name[0].upper() + name[1:]
        owner = f"{module}.{self.pkg}."
        if self.lang == "py":
            code = f"def {name}{signature}:\n" + indent(body, "    ")
            owner += stem + "."
        elif self.lang == "kt":
            code = f"fun {name}{signature} " + body
        else:
            ret, args = signature.split("(", 1)
            code = (f"public final class {stem} {{\n    public static {ret} {name}({args} {{\n"
                    + indent(body, "        ") + "\n    }\n}")
            owner += stem + "."
        return self.source(module, stem, imports + code), owner + name

    def finish(self, prompt, *, edits=(), bad=(), tests="", rules=(), current=None, attachments=(), history=(),
               citations=(), aliases=(), answer=None, fault=None, topics=()):
        if edits:
            assert tests and bad
        else:
            assert answer is not None and fault is not None
        self.task.update(prompt=prompt, edits=list(edits), mode="edit" if edits else "ask", citations=list(citations))
        if current:
            self.task["current"] = current
        if attachments:
            self.task["attachments"] = list(attachments)
        if history:
            self.task["history"] = list(history)
        if aliases:
            self.task["aliases"] = list(aliases)
        cases[self.key] = self.task
        oracles[self.key] = dict(tests=tests, rules=rules, bad=list(bad), answer=answer, fault=fault, topics=topics)


def repair(lang, slot, family, name, signature, old, good, wrong, requirement, probes, *, history=(),
           peer=None, rules=(), effects=""):
    group = "style" if peer else "recovery" if history else "fix"
    case = Case(lang, group, slot, family, name)
    path, callee = case.method(name, signature, old)
    pad = {"py": "    ", "kt": "", "java": "        "}[lang]
    change = lambda code: modify(path, indent(old, pad), indent(code, pad))
    if peer:
        case.method(*peer)
        prompt = f"实现 {name}。{requirement} 沿用同包相邻实现的写法和命名约定。"
    elif history:
        prompt = f"{name} 还是有问题。{requirement}"
    else:
        prompt = f"修复 {name}。{requirement}"
    tests = assertions(lang, callee, probes)
    if effects:
        tests += "\n" + effects.replace("@call", callee)
    case.finish(prompt + " 只改目标函数，保留签名。", current=path, history=history, edits=[change(good)],
                bad=[change(wrong)], tests=tests, rules=rules)
