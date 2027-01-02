package dev.luke.assistant

import java.net.URI
import java.util.Locale

enum class Backend(val label: String, val base: String, val defaultModel: String) {
    DEEPSEEK("DeepSeek", "https://api.deepseek.com", "deepseek-flash"),
    COMPATIBLE("OpenAI", "https://api.openai.com/v1", ""),
    BAILIAN("阿里云百炼（北京）", "https://dashscope.aliyuncs.com/compatible-mode/v1", ""),
    OPENROUTER("OpenRouter", "https://openrouter.ai/api/v1", ""),
    OLLAMA("Ollama", "http://127.0.0.1:11434", "qwen2.5-coder:7b");
    override fun toString() = label
}

enum class Effort(val label: String) {
    DEFAULT("默认"), NONE("关"), MINIMAL("极低"), LOW("低"), MEDIUM("中"), HIGH("高"), XHIGH("超高"), MAX("最大");

    companion object {
        private val snapshot = Regex("-[0-9]{4}-[0-9]{2}-[0-9]{2}$")
        private val standard = listOf(DEFAULT, LOW, MEDIUM, HIGH)
        private val optional = listOf(DEFAULT, NONE, LOW, MEDIUM, HIGH)
        private val deepSeek = listOf(NONE, LOW, HIGH, MAX)

        fun responsesLevels(model: String): List<Effort>? = when (model.replace(snapshot, "")) {
            "gpt-5.2-pro", "gpt-5.4-pro", "gpt-5.5-pro" -> listOf(DEFAULT, MEDIUM, HIGH, XHIGH)
            "gpt-5.3-codex" -> standard + XHIGH
            else -> null
        }

        // Chat Completions accepts fewer levels than Responses on some models.
        fun choices(backend: Backend, model: String): List<Effort> {
            if (backend == Backend.DEEPSEEK) return deepSeek
            if (backend != Backend.COMPATIBLE) return listOf(DEFAULT)
            return when (model.substringAfterLast('/').lowercase().replace(snapshot, "")) {
                "gpt-6.3-astra", "gpt-6.2-astra", "gpt-6.2-sol", "gpt-6.1-sol", "gpt-6-astra" -> standard + XHIGH
                "gpt-6-sol", "gpt-6-luna", "gpt-6.1-terra", "gpt-5.6", "gpt-5.6-sol", "gpt-5.6-terra", "gpt-5.6-luna",
                "gpt-5.5", "gpt-5.4", "gpt-5.4-mini", "gpt-5.4-nano", "gpt-5.2" -> optional + XHIGH
                "gpt-5.1" -> optional
                "gpt-5", "gpt-5-mini", "gpt-5-nano" -> listOf(DEFAULT, MINIMAL, LOW, MEDIUM, HIGH)
                "o1", "o3", "o3-mini", "o4-mini" -> standard
                "deepseek-flash", "deepseek-v4-pro" -> listOf(DEFAULT) + deepSeek
                else -> listOf(DEFAULT)
            }
        }
    }
}

data class Endpoint(val backend: Backend, val address: String, val model: String, val credentialId: String,
                    val effort: Effort = if (backend == Backend.DEEPSEEK) Effort.NONE else Effort.DEFAULT) {
    val base = if (backend == Backend.DEEPSEEK) backend.base else address.trim().trimEnd('/')
    val officialOpenAI get() = backend == Backend.COMPATIBLE && base == Backend.COMPATIBLE.base
    val usesResponses get() = officialOpenAI && Effort.responsesLevels(model) != null
    val codexResponses get() = usesResponses && model.startsWith("gpt-5.3-codex")
    val streaming get() = !(usesResponses && model.startsWith("gpt-5.5-pro"))
    val chatFill get() = officialOpenAI || backend == Backend.OPENROUTER
    val efforts get() = when {
        officialOpenAI -> Effort.responsesLevels(model) ?: Effort.choices(backend, model)
        else -> Effort.choices(backend, model)
    }
    val fillEfforts get() = if (officialOpenAI) efforts.filterNot { it == Effort.DEFAULT } else emptyList()
    val requiresKey get() = backend == Backend.DEEPSEEK || backend == Backend.BAILIAN || backend == Backend.OPENROUTER || officialOpenAI
    val currency get() = if (backend == Backend.BAILIAN) "CNY" else "USD"
    val gptChat get() = officialOpenAI || (backend == Backend.COMPATIBLE && efforts.size > 1 &&
        !model.substringAfterLast('/').startsWith("deepseek-", ignoreCase = true))
    val thinking get() = effort != Effort.NONE && effort != Effort.DEFAULT
    val outputLimit get() = if (reasoningBudget) 16384 else 4096
    val reasoningBudget get() = thinking || (effort == Effort.DEFAULT && efforts.size > 1)
    private fun validatedBase(): String {
        val origin = runCatching { URI(base) }.getOrNull()
        require(origin?.host != null && origin.userInfo == null && origin.query == null && origin.fragment == null) {
            "请输入不含密钥、参数或片段的 API 基础地址。"
        }
        val local = origin.host.lowercase(Locale.ROOT) in setOf("localhost", "127.0.0.1", "[::1]")
        require(origin.scheme == "https" || (origin.scheme == "http" && local)) { "远程服务需要 HTTPS，本机服务可使用 HTTP。" }
        if (backend == Backend.OPENROUTER) require(base == backend.base)
        if (backend == Backend.BAILIAN) require(base == backend.base ||
            base.matches(Regex("https://[a-zA-Z0-9-]{1,63}[.]cn-beijing[.]maas[.]aliyuncs[.]com/compatible-mode/v1")))
        return base
    }
    fun modelsUri(): URI {
        val root = validatedBase()
        return URI(when (backend) {
            Backend.BAILIAN -> root.removeSuffix("/compatible-mode/v1") + "/api/v1/models"
            Backend.OPENROUTER -> "$root/models/user"
            Backend.OLLAMA -> "$root/api/tags"
            else -> "$root/models"
        })
    }
    fun uri(chat: Boolean): URI {
        require(model.isNotBlank()) { "请先选择模型。" }
        val path = when (backend) {
            Backend.OLLAMA -> if (chat) "/api/chat" else "/api/generate"
            Backend.DEEPSEEK -> if (chat) "/chat/completions" else "/beta/completions"
            Backend.OPENROUTER -> "/chat/completions"
            Backend.BAILIAN -> {
                require(chat) { "请独立配置支持前后缀的行内补全模型。" }
                "/chat/completions"
            }
            Backend.COMPATIBLE -> when {
                usesResponses -> "/responses"
                chat || officialOpenAI -> "/chat/completions"
                else -> "/completions"
            }
        }
        return URI(validatedBase() + path)
    }
    val keyId get() = "dev.luke.assistant/" + credentialId + "/" + base
}

data class Turn(val role: String, val content: String)
data class Infill(val prefix: String, val suffix: String, val limit: Int = 128)
// Input includes all reads and writes. Null means unreported, including for old saved conversations.
data class Usage(val input: Int, val output: Int, val cachedInput: Int? = null,
                 val cacheWrite: Int? = null, val cacheWrite30m: Int? = null, val cacheWrite12h: Int? = null)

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
    fun clean(raw: String, suffix: String, capped: Boolean = false): String {
        if (raw.isBlank() || raw.contains("```") || raw.contains("<think>")) return ""
        if (Regex("""(?i)^\s*(?:here(?:'s| is) (?:the|an?) |sure[!,]|以下是|这段代码|建议使用|可以这样)""").containsMatchIn(raw)) return ""
        val complete = if (capped) raw.substringBeforeLast('\n', "") else raw
        val text = complete.replace("\r\n", "\n").trimEnd()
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
