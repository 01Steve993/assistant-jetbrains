package dev.luke.assistant

import java.net.URI
import java.util.Locale

enum class Backend(val label: String, val base: String, val defaultModel: String) {
    DEEPSEEK("DeepSeek", "https://api.deepseek.com", "deepseek-flash"),
    COMPATIBLE("OpenAI 兼容", "https://api.openai.com/v1", ""),
    OLLAMA("Ollama", "http://127.0.0.1:11434", "qwen2.5-coder:7b");
    override fun toString() = label
}

data class Endpoint(val backend: Backend, val address: String, val model: String, val credentialId: String) {
    val base = if (backend == Backend.DEEPSEEK) backend.base else address.trim().trimEnd('/')
    private fun validatedBase(): String {
        val origin = runCatching { URI(base) }.getOrNull()
        require(origin?.host != null && origin.userInfo == null && origin.query == null && origin.fragment == null) {
            "请输入不含密钥、参数或片段的 API 基础地址。"
        }
        val local = origin.host.lowercase(Locale.ROOT) in setOf("localhost", "127.0.0.1", "[::1]")
        require(origin.scheme == "https" || (origin.scheme == "http" && local)) { "远程服务需要 HTTPS，本机服务可使用 HTTP。" }
        return base
    }
    fun modelsUri() = URI(validatedBase() + if (backend == Backend.OLLAMA) "/api/tags" else "/models")
    fun uri(chat: Boolean): URI {
        require(model.isNotBlank()) { "请先选择模型。" }
        val path = when (backend) {
            Backend.OLLAMA -> if (chat) "/api/chat" else "/api/generate"
            Backend.DEEPSEEK -> if (chat) "/chat/completions" else "/beta/completions"
            Backend.COMPATIBLE -> if (chat) "/chat/completions" else "/completions"
        }
        return URI(validatedBase() + path)
    }
    val keyId get() = "dev.luke.assistant/" + credentialId + "/" + base
}

data class Turn(val role: String, val content: String)
data class Infill(val prefix: String, val suffix: String, val limit: Int = 128)
data class Usage(val input: Int, val output: Int)

data class Snapshot(val file: String, val stamp: Long, val text: String, val start: Int, val end: Int) {
    val selection get() = text.substring(start, end)
    fun matches(path: String, version: Long, now: String) = file == path && stamp == version && text == now
    fun replace(replacement: String): String {
        require(replacement.isNotBlank()) { "没有可以应用的代码。" }
        return text.replaceRange(start, end, replacement)
    }
}

object Suggestions {
    // Trim overlap with existing code at the cursor, including a closing delimiter.
    fun clean(raw: String, suffix: String): String {
        if (raw.isBlank() || raw.contains("```") || raw.contains("<think>")) return ""
        if (Regex("""(?i)^\s*(?:here(?:'s| is) (?:the|an?) |sure[!,]|以下是|这段代码|建议使用|可以这样)""").containsMatchIn(raw)) return ""
        val text = raw.replace("\r\n", "\n").trimEnd()
        val max = minOf(512, text.length, suffix.length)
        for (n in max downTo 1) {
            if (text.regionMatches(text.length - n, suffix, 0, n) &&
                (n >= 3 || text.last() in ")]};,\"'")) return text.dropLast(n).trimEnd()
        }
        return text
    }

    // Edit mode uses a single fenced replacement. Never interpret free-form prose as an edit.
    fun replacement(response: String): String? {
        val normalized = response.replace("\r\n", "\n").trim()
        val lines = normalized.lines()
        if (lines.size < 3 || !Regex("^```[a-zA-Z0-9_+#.-]*$").matches(lines.first()) ||
            lines.last() != "```") return null
        val body = lines.subList(1, lines.lastIndex).joinToString("\n")
        return body.takeIf { it.isNotBlank() && !it.contains("```") && !Regex("""(?m)^(?:diff --git |@@ |\*\*\* (?:Begin Patch|Update File:)|--- [ab]/|\+\+\+ [ab]/)""").containsMatchIn(it) }
    }
}
