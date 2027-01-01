"""Original, self-contained release fixtures. Public records motivate behavior only."""
from textwrap import indent
from routing.bank import Case, assertions, cases, literal, modify


class Scenario(Case):
    def __init__(self, lang, group, family, symbol, high, cause, origin):
        self.lang = lang
        self.key = f"{lang}-{family}"
        assert self.key not in cases
        repo = family.replace("-", "")
        self.pkg = "field." + repo
        self.files = []
        self.task = dict(id=self.key, group=group, symbol=symbol, sources=self.files, citations=[], family=family,
                         repo=repo, language={"py": "python", "kt": "kotlin", "java": "java"}[lang],
                         pilot=False, risk="high" if high else "ordinary", split="release",
                         rootCause=cause, origin=origin)


def change(lang, family, name, signature, old, good, wrong, requirement, probes, high, cause,
           origin, *, failure=None, peer=None, rules=(), imports="", effects=""):
    group = "style" if peer else "recovery" if failure else "fix"
    if group != "style":
        repo, number = origin.rsplit("/", 1)
        origin = f"https://github.com/{repo}/pull/{number}"
    c = Scenario(lang, group, family, name, high, cause, origin)
    path, callee = c.method(name, signature, old, imports=imports)
    pad = {"py": "    ", "kt": "", "java": "        "}[lang]
    def patch(code):
        return modify(path, indent(old, pad), indent(code, pad))
    checks = assertions(lang, callee, probes)
    if effects:
        checks += "\n" + effects.replace("@call", callee)
    history = []
    if failure:
        args, expected = probes[0]
        target = f"{callee}({args})"
        value = literal(lang, expected)
        if lang == "py":
            test = c.source("app", "test_public",
                            f"import {path[:-3].replace('/', '.')}\n\ndef test_example():\n    assert {target} == {value}")
        elif lang == "kt":
            test = c.source("app", "PublicExample", f"fun verifyExample() {{ if ({target} != {value}) throw AssertionError() }}")
        else:
            test = c.source("app", "PublicExample",
                            "public final class PublicExample {\n    public static void verifyExample() {\n"
                            f"        if (!java.util.Objects.equals({target}, {value})) throw new AssertionError();\n    }}\n}}")
        c.task["visibleTest"] = test
        check = {"py": test[:-3].replace("/", ".") + ".test_example()",
                 "kt": "app." + c.pkg + ".verifyExample()",
                 "java": "app." + c.pkg + ".PublicExample.verifyExample();"}[lang]
        checks += "\n" + check
        history = [dict(prompt=f"实现 {name}。{requirement}", answer="已提出初版修改，尚未验证所有边界。")]
        prompt = f"{name} 的公开测试仍失败。{failure} 按原要求修复实现，不能改动测试。"
    elif peer:
        c.method(*peer)
        prompt = f"实现 {name}。{requirement} 请先查阅同包的 {peer[0]}，沿用其中的处理方式、结构和命名习惯。"
    else:
        prompt = f"修复 {name}。{requirement}"
    c.finish(prompt + " 保留公开签名，只修改目标源文件。", current=path, history=history,
             edits=[patch(good)], bad=[patch(wrong)], tests=checks, rules=rules)
