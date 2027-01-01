package dev.luke.assistant

fun pythonTemplateChecks(verify: (Boolean) -> Unit) {
    val text = listOf(
        "tag = f'{build_label(x)} {key}'",
        "raw = Fr\"{{noise()}} {label(x)!s:>{width()}}\"",
        "num = rF'{items[offset():end()]:noise()}'",
        "title = F'''line 1 {show('noise()')}",
        "line 2 {f\"{inner(2)}\"} noise()'''",
        "plain = '{noise()}'  # f'{noise()}'",
        "ok = 'yes' if\"{noise()}\" else 'no'",
        "mapping = f\"{ {'a': load()}['a'] }\"",
        "trailing()"
    ).joinToString("\n")
    val code = codeOnly(text, "py")
    verify(code.lines().map(String::length) == text.lines().map(String::length))
    for (call in listOf("build_label(x)", "label(x)!", "width()", "offset()", "end()", "show(",
            "inner(2)", "load()", "trailing()")) {
        verify(code.indexOf(call) == text.indexOf(call))
    }
    verify("noise" !in code)
    verify("not_code" !in codeOnly("f'{{not_code()}}'", "py"))
    verify("actual()" in codeOnly("f'{{{actual()}}}'", "py"))
    verify("render(" in codeOnly("f'{render('foo')", "py"))
    verify("hidden" !in codeOnly("f\"{hidden()}\"", "kt"))
}
