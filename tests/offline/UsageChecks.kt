package dev.luke.assistant

import com.google.gson.JsonParser
import com.sun.net.httpserver.HttpServer
import java.math.BigDecimal
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

suspend fun usageChecks(verify: (Boolean) -> Unit) {
    val rates = TokenRates("2.50".toBigDecimal(), "8".toBigDecimal(), "0.25".toBigDecimal())
    verify(rates.estimate(Usage(100, 4, 60))?.compareTo("0.000147".toBigDecimal()) == 0)
    verify(rates.estimate(Usage(1, 0, 1))?.compareTo("0.00000025".toBigDecimal()) == 0)
    verify(rates.estimate(Usage(100, 4)) == null)
    verify(rates.estimate(Usage(0, 0))?.signum() == 0)
    verify(rates.copy(cachedInput = null).estimate(Usage(100, 4))?.compareTo("0.000282".toBigDecimal()) == 0)
    verify(rates.copy(cachedInput = "2.5".toBigDecimal()).estimate(Usage(100, 4)) == rates.estimate(Usage(100, 4, 0)))
    verify(runCatching { rates.copy(input = BigDecimal.ONE.negate()) }.isFailure)

    val turns = listOf(Turn("user", "Hello"))
    val openAI = Endpoint(Backend.COMPATIBLE, Backend.COMPATIBLE.base, "gpt-5", "chat")
    fun payload(e: Endpoint) = JsonParser.parseString(Client.payload(e, turns, null)).asJsonObject
    verify(payload(openAI)["stream_options"].asJsonObject["include_usage"].asBoolean)
    val deepSeek = Endpoint(Backend.DEEPSEEK, Backend.DEEPSEEK.base, Backend.DEEPSEEK.defaultModel, "chat")
    verify(payload(deepSeek)["stream_options"].asJsonObject["include_usage"].asBoolean)
    val native = JsonParser.parseString(Client.payload(deepSeek, null, Infill("import ", ""))).asJsonObject
    verify(native["stream_options"].asJsonObject["include_usage"].asBoolean)
    verify(native["prompt"].asString == "import " && native.has("suffix") && !native.has("messages"))
    val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    val response = AtomicReference<String>()
    val sent = AtomicInteger()
    server.createContext("/") { exchange ->
        exchange.use {
            sent.incrementAndGet()
            it.requestBody.readAllBytes()
            val bytes = response.get().toByteArray()
            it.sendResponseHeaders(200, bytes.size.toLong())
            it.responseBody.write(bytes)
        }
    }
    server.start()
    try {
        val target = openAI.copy(address = "http://127.0.0.1:${server.address.port}")
        verify(!payload(target).has("stream_options"))
        var dispatches = 0
        val blocked = ServiceProblem("本地拦截")
        val failure = runCatching {
            Client.stream(target, "", turns, beforeDispatch = { info ->
                verify(info == null)
                dispatches++
                throw blocked
            })
        }.exceptionOrNull()
        verify(failure === blocked && dispatches == 1 && sent.get() == 0)
        val rejected = runCatching {
            Client.stream(openAI, "", turns, beforeDispatch = { dispatches++ })
        }.exceptionOrNull()
        verify(rejected is ServiceProblem && dispatches == 1 && sent.get() == 0)
        suspend fun chat(usage: String): Usage? {
            response.set("""data: {"choices":[{"delta":{"content":"ok"},"finish_reason":"stop"}],"usage":null}
                |data: {"choices":[],"usage":$usage}
                |data: [DONE]
            """.trimMargin())
            val reply = Client.stream(target, "", turns = turns, beforeDispatch = { dispatches++ })
            verify(dispatches == sent.get() + 1)
            verify(reply.finished && reply.text == "ok")
            return reply.usage
        }
        val counts = """"prompt_tokens":100,"completion_tokens":4"""
        verify(chat("""{$counts,"prompt_tokens_details":{"cached_tokens":60}}""") == Usage(100, 4, 60))
        verify(chat("""{$counts,"prompt_cache_hit_tokens":0}""") == Usage(100, 4, 0))
        verify(chat("""{$counts,"prompt_cache_hit_tokens":101}""") == Usage(100, 4))
        verify(chat("""{$counts,"prompt_tokens_details":null}""") == Usage(100, 4))
        verify(chat("null") == null)
        verify(chat("""{"prompt_tokens":15}""") == null)
        for (invalid in listOf("-1", "2147483648", "1.5", "true", "null", "\"10\"", "{}")) {
            verify(chat("""{"prompt_tokens":$invalid,"completion_tokens":0}""") == null)
        }
        val ollama = target.copy(backend = Backend.OLLAMA)
        response.set("""{"message":{"content":"ok"},"done":true,"prompt_eval_count":14,"eval_count":5}""")
        verify(Client.stream(ollama, "", turns = turns).usage == Usage(14, 5))
        response.set("""{"message":{"content":"ok"},"done":true,"eval_count":5}""")
        verify(Client.stream(ollama, "", turns = turns).usage == null)
    } finally {
        server.stop(0)
    }
}
