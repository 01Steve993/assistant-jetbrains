package dev.luke.assistant

fun kotlinTemplateChecks(verify: (Boolean) -> Unit) {
    val src = listOf(
        "val a = \"log: \${label(i)} label(0)\"",
        "val b = \"\\\${noise()} \$label(0)\"",
        "val c = \"\"\"raw \${tags.map { \"\${tag(it)}\" }}",
        "noise() \${wrap(\"}\", '}', /* } */ actual())}\"\"\"",
        "/* outer /* inner */ noise() */ val d = \"\${show(1)}\"",
        "val e = \"\${",
        "    run { // } noise()",
        "        render(i) }",
        "}\"; complete()"
    ).joinToString("\n")
    for (type in listOf("kt", "kts")) {
        val code = codeOnly(src, type)
        verify(code.length == src.length)
        verify(code.lines().map { it.length } == src.lines().map { it.length })
        for (call in listOf("label(i)", "tags.map", "tag(it)", "wrap(", "actual()", "show(1)", "render(i)", "complete()")) {
            verify(code.indexOf(call) == src.indexOf(call))
        }
        verify("noise" !in code && "label(0)" !in code)
        verify(code.indexOf("label", src.indexOf("val b")) == src.indexOf("label", src.indexOf("val b")))
        verify(codeOnly("\"\${a()}\" + \"\${b()}\"", type).trim() == "a()   +    b()")
        verify(codeOnly("\"\${call(\"abc\")", type).contains("call("))
        verify("last()" in codeOnly("\"unterminated\nlast()", type))
    }
    for (type in listOf("java", "py")) verify("label(i)" !in codeOnly(src.lineSequence().first(), type))
}
