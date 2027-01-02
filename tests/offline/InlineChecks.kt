package dev.luke.assistant

internal fun inlineChecks(verify: (Boolean) -> Unit) {
    fun line(vararg chunks: String, suffix: String = ""): List<String> {
        val stream = InlineFirstLine(suffix)
        return chunks.mapNotNull(stream::add)
    }
    verify(line("load(", ")\r", "\n   ", "next", "(arg)") == listOf("load()"))
    verify(line("val n = ", "value + 2\nnext", suffix = "\n}") == listOf("val n = value + 2"))
    verify(line("do", "ne()\nnext", suffix = ");").isEmpty())
    verify(line("done()", "\n   ").isEmpty())
    verify(line("load()\n    repo.lo").isEmpty())
    verify(line("lo", "ad()\n    .then()").isEmpty())
    verify(line("if (value", " > 0) {\n   foo()").isEmpty())
    verify(line("return \"line", "\nnext").isEmpty())
    verify(line("send(", "\nname,").isEmpty())
    verify(line("call", "() +\n  something").isEmpty())
    verify(line("do", "ne()\n```").isEmpty())
    verify(line("here is ", "the answer\nfirst()").isEmpty())
    verify(line("print", "(\"😊\")\n  return value") == listOf("print(\"😊\")"))
}
