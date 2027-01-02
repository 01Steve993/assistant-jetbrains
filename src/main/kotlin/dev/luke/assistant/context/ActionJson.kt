package dev.luke.assistant

import com.google.gson.*
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import java.io.IOException
import java.io.StringReader

// Gson's ordinary object decoder silently replaces duplicate keys before validation.
internal fun strictPacket(text: String): JsonElement? {
    if (text.length > 500_000) return null
    val reader = JsonReader(StringReader(text)).apply { strictness = Strictness.STRICT }
    fun valid(s: String) = s.also { require(it.codePoints().noneMatch { c -> c in 0xD800..0xDFFF }) }
    fun read(depth: Int): JsonElement {
        require(depth <= 16)
        return when (reader.peek()) {
            JsonToken.BEGIN_OBJECT -> JsonObject().apply {
                reader.beginObject()
                while (reader.hasNext()) {
                    val name = valid(reader.nextName())
                    require(!has(name) && size() < 128)
                    add(name, read(depth + 1))
                }
                reader.endObject()
            }
            JsonToken.BEGIN_ARRAY -> JsonArray().apply {
                reader.beginArray()
                while (reader.hasNext()) {
                    require(size() < 256)
                    add(read(depth + 1))
                }
                reader.endArray()
            }
            JsonToken.STRING -> JsonPrimitive(valid(reader.nextString()))
            JsonToken.NUMBER, JsonToken.BOOLEAN, JsonToken.NULL -> JsonParser.parseReader(reader)
            else -> throw IllegalArgumentException()
        }
    }
    return try {
        read(0).takeIf { reader.peek() == JsonToken.END_DOCUMENT }
    } catch (_: IOException) { null }
      catch (_: IllegalArgumentException) { null }
      catch (_: JsonParseException) { null }
}

// An exact code block is supported for proposals only, never for executable requests.
internal fun actionObject(raw: String, proposals: Boolean): JsonObject? {
    val text = raw.trim()
    val fenced = text.startsWith("```")
    val body = if (!fenced) text else {
        if (!proposals || text.substringBefore('\n').trimEnd().lowercase() !in setOf("```", "```json") ||
            !text.endsWith("\n```")) return null
        text.substringAfter('\n').removeSuffix("```").trim()
    }
    if (!body.startsWith('{')) return null
    val obj = strictPacket(body)?.takeIf { it.isJsonObject }?.asJsonObject ?: return null
    if (obj.has("external_tool") && (fenced || obj.keySet().any { it != "external_tool" && it != "title" })) return null
    return obj.takeIf { !fenced || it.has("edits") && !it.has("tools") && !it.has("command") }
}
