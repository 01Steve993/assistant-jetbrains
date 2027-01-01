package dev.luke.assistant

import com.google.gson.JsonParser
import com.intellij.diff.comparison.ComparisonManager
import com.intellij.diff.comparison.ComparisonPolicy
import com.intellij.openapi.progress.EmptyProgressIndicator

data class Editable(val id: String, val path: String, val text: String)

internal class EditAnchorProblem(val id: String) : ServiceProblem("无法唯一定位修改，未写入。请缩小范围或重试。")

object Edits {
    private fun invalid(): Nothing = throw ServiceProblem("无法唯一定位修改，未写入。请缩小范围或重试。")

    // All offsets refer to the original snapshot. Reject the entire reply on any unknown field or ID.
    fun parse(raw: String, files: List<Editable>, ranges: Map<String, List<IntRange>>? = null): Map<String,String> {
        if (raw.length > 500000 || files.isEmpty() || files.map { it.id }.distinct().size != files.size) invalid()
        val value = raw.trim()
        val data = if (value.startsWith("```")) Suggestions.replacement(value) ?: invalid() else value
        try {
            val root = JsonParser.parseString(data).asJsonObject
            if (root.keySet() != setOf("edits")) invalid()
            val edits = root.getAsJsonArray("edits")
            if (edits.size() > 200) invalid()
            val all = files.associateBy { it.id }
            val pieces = mutableMapOf<String, MutableList<Part>>()
            for (item in edits) {
                val obj = item.asJsonObject
                if (obj.keySet() != setOf("id","before","after")) invalid()
                fun field(name: String): String {
                    val s = obj[name]
                    if (!s.isJsonPrimitive || !s.asJsonPrimitive.isString) invalid()
                    val text = s.asString.replace("\r\n", "\n")
                    if ('\u0000' in text || '\r' in text) invalid()
                    return text
                }
                val id = field("id")
                val text = all[id]?.text ?: invalid()
                val before = field("before")
                val after = field("after")
                if (before.isEmpty() && text.isNotEmpty()) throw EditAnchorProblem(id)
                val pos = if (before.isEmpty()) 0 else text.indexOf(before)
                if (pos < 0 || (before.isNotEmpty() && text.lastIndexOf(before) != pos)) throw EditAnchorProblem(id)
                if (ranges != null && ranges[id].orEmpty().none { pos >= it.first && pos + before.length <= it.last + 1 })
                    throw EditAnchorProblem(id)
                val changes = pieces.getOrPut(id) { mutableListOf() }
                if (changes.any { it.start == pos || it.start < pos + before.length && it.end > pos }) throw EditAnchorProblem(id)
                changes.add(Part(pos, pos + before.length, after))
            }
            return pieces.mapValues { (id, parts) -> render(all.getValue(id).text, parts) }
                .filter { (id, revised) -> all.getValue(id).text != revised }
        } catch (ex: ServiceProblem) { throw ex }
        catch (_: RuntimeException) { invalid() }
    }
}

enum class Decision { PENDING, ACCEPTED, REJECTED }
class Part(val start: Int, val end: Int, val replacement: String) {
    var decision = Decision.PENDING
        internal set
}

fun render(base: String, include: List<Part>): String = buildString {
    var from = 0
    for (p in include.sortedBy { it.start }) {
        require(p.start >= from && p.end in p.start..base.length)
        append(base, from, p.start)
        append(p.replacement)
        from = p.end
    }
    append(base, from, base.length)
}

// Derive reviewable regions from the final text, even when a model returned a whole file as one edit.
fun segments(original: String, revised: String): List<Part> {
    if (original == revised) return emptyList()
    val fragments = ComparisonManager.getInstance().compareLines(
        original, revised, ComparisonPolicy.DEFAULT, EmptyProgressIndicator())
    val parts = fragments.map {
        Part(it.startOffset1, it.endOffset1, revised.substring(it.startOffset2, it.endOffset2))
    }
    if (parts.isNotEmpty() && render(original, parts) == revised) return parts
    // A trailing newline can be represented by an empty final line. Keep exact bytes here.
    return listOf(Part(0, original.length, revised))
}
