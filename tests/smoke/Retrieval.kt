package sandbox

import com.intellij.openapi.application.ApplicationInfo
import com.intellij.openapi.project.DumbService
import dev.luke.assistant.*
import java.io.File

internal suspend fun retrievalCheck(files: ProjectFiles, report: File, requireAll: Boolean = true) {
    // Eight equally named declarations, queried once from their package and once through an import.
    val ext = when (ApplicationInfo.getInstance().build.productCode) {
        "AI" -> "kt"
        "IU" -> "java"
        else -> "py"
    }
    var searchHits = 0
    var hintHits = 0
    var symbols = 0
    var members = 0
    var count = 0
    val searches = mutableListOf<Long>()
    val completions = mutableListOf<Long>()
    val rows = mutableListOf<Map<String, Number>>()
    fun heap() = (Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()) / (1 shl 20)
    val start = heap()
    var peak = start
    val loader = ProjectSearch(files)
    for (index in 0..7) {
        val folder = "warehouses/region$index"
        val expected = "data/$folder/" + if (ext == "py") "stock_port.py" else "StockPort.$ext"
        val local = (if (ext == "py") "data" else "app") + "/$folder/Local.$ext"
        for (path in listOf(local, "app/Import$index.$ext")) {
            DumbService.getInstance(files.project).waitForSmartMode()
            val file = checkNotNull(loader.resolve(path))
            val before = checkNotNull(files.text(file)).substringBeforeLast("port.lo") + "port.lo"
            val search = ProjectSearch(files)
            search.excerpt(file, 1, 100, 1200)
            val t = System.nanoTime()
            val result = search.execute(ToolCall("find_symbol", "StockPort"), file)
            val hits = result.lineSequence().map { it.substringBefore(':') }.distinct().take(5).toList()
            val u = System.nanoTime()
            var matched = 0
            val hints = files.hints(file, before) { _, body -> matched += body.length }
                .filter { !it.isExample && "lookup" in it.code }
                .sortedByDescending { it.score }.map { it.source }.distinct().take(5)
            val v = System.nanoTime()
            searches += (u - t) / 1000
            completions += (v - u) / 1000
            peak = maxOf(peak, heap())
            rows += mapOf("symbolRank" to hits.indexOf(expected) + 1, "memberRank" to hints.indexOf(expected) + 1,
                "symbolUs" to searches.last(), "memberUs" to completions.last(), "symbolChars" to result.length,
                "matchedBodyChars" to matched, "heapMiB" to peak)
            if (expected in hits) searchHits++
            if (expected in hints) hintHits++
            symbols += hits.count { it.startsWith("data/") || it.startsWith("app/") }
            members += hints.size
            if (expected !in hits || expected !in hints) report.appendText("MISS $path $expected search=$hits hints=$hints\n")
            count++
        }
    }
    fun median(values: List<Long>): Long = values.sorted().let { (it[it.lastIndex / 2] + it[it.size / 2]) / 2000 }
    report.appendText("Recall@5 $ext symbols=$searchHits/$count members=$hintHits/$count · " +
        "median ms ${median(searches)}/${median(completions)} · IDE heap MiB $start/$peak/${heap()}\n")
    report.appendText("Distractors@5 $ext symbols=${symbols - searchHits}/$symbols members=${members - hintHits}/$members\n")
    report.resolveSibling("retrieval.json").writeText(com.google.gson.Gson().toJson(rows))
    if (requireAll) check(searchHits == count && hintHits == count)
}
