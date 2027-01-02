package dev.luke.assistant

import com.sun.net.httpserver.HttpServer
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.*
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

fun main() = runBlocking {
    val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    System.setProperty("fixture.port", server.address.port.toString())
    val routerKey = "fake-test-key"
    val requests = AtomicInteger()
    val generation = AtomicInteger()
    val fallback = AtomicInteger()
    val accountStatus = AtomicInteger(200)
    val generationStatus = AtomicInteger(200)
    val latest = AtomicReference<JsonObject>()
    val latestPath = AtomicReference<String>()
    val accept = AtomicReference<String>()
    val catalog = """{"data":[{"id":"acme/code","name":"Acme shared code model","architecture":{"input_modalities":["text"],"output_modalities":["text"]},"endpoints":["/api/v1/chat/completions"],"supported_parameters":["max_tokens","reasoning","structured_outputs"],"top_provider":{"max_completion_tokens":80},"reasoning":{"supported_efforts":["high","low","none"]}}]}"""
    val accountModels = AtomicReference(catalog)
    val fake = """{"error":{"message":"FAKE_CREDENTIAL_MUST_NEVER_BE_SHOWN"}}"""
    server.createContext("/") { exchange ->
        exchange.use { http ->
            check(http.requestHeaders.getFirst("Authorization") == "Bearer $routerKey")
            val path = http.requestURI.path
            var status = 200
            val response = when (path) {
                "/router/models/user" -> {
                    requests.incrementAndGet()
                    status = accountStatus.get()
                    if (status == 200) accountModels.get() else fake
                }
                "/router/models" -> { fallback.incrementAndGet(); catalog }
                else -> {
                    generation.incrementAndGet()
                    latest.set(JsonParser.parseString(http.requestBody.reader().readText()).asJsonObject)
                    latestPath.set(path)
                    accept.set(http.requestHeaders.getFirst("Accept"))
                    status = generationStatus.get()
                    when {
                        status != 200 -> fake
                        path == "/openai/responses" && accept.get() == "application/json" -> """{"object":"response","status":"completed","output":[{"type":"message","content":[{"type":"output_text","text":"pro"}]}],"usage":{"input_tokens":10,"output_tokens":1}}"""
                        path == "/openai/responses" -> """data: {"type":"response.output_text.delta","delta":"codex"}
                            |data: {"type":"response.completed","response":{"status":"completed","usage":{"input_tokens":100,"output_tokens":7,"input_tokens_details":{"cached_tokens":23}}}}""".trimMargin()
                        path == "/deepseek/beta/completions" -> """data: {"choices":[{"text":"b","finish_reason":"stop"}]}
                            |data: {"choices":[],"usage":{"prompt_tokens":50,"completion_tokens":1,"prompt_cache_hit_tokens":42,"prompt_cache_miss_tokens":8}}
                            |data: [DONE]""".trimMargin()
                        else -> """data: {"choices":[{"delta":{"content":"x"},"finish_reason":"stop"}]}
                            |data: {"choices":[],"usage":{"cost":0.002,"prompt_tokens":100,"completion_tokens":2,"prompt_tokens_details":{"cached_tokens":50,"cache_write_tokens":40}}}
                            |data: [DONE]""".trimMargin()
                    }
                }
            }
            val bytes = response.toByteArray()
            http.sendResponseHeaders(status, bytes.size.toLong())
            http.responseBody.write(bytes)
        }
    }
    server.start()
    try {
        val profile = Profile(Backend.OPENROUTER, Backend.OPENROUTER.base, "acme/code")
        val base = Config(chat = profile, fill = profile)
        val endpoint = base.target(true)
        val origin = "http://127.0.0.1:${server.address.port}"
        check(Backend.OPENROUTER.base == "$origin/router")
        check(Backend.COMPATIBLE.base == "$origin/openai")
        check(Backend.DEEPSEEK.base == "$origin/deepseek")
        val info = Catalog.requireModel(endpoint, routerKey)
        val config = base.withEffort(Effort.HIGH, info = info).withFillEffort(Effort.LOW, info)
        val fill = Infill("let x = ", "()", 128)
        val turns = listOf(Turn("user", "fixture"))
        var dispatches = 0
        val reply = Client.stream(config.target(false), routerKey, fill = fill, beforeDispatch = {
            check(it == info)
            dispatches++
        })
        check(dispatches == 1)
        check(reply.text == "x" && reply.usage == Usage(100, 2, 50, 40) && reply.reported?.amount?.toPlainString() == "0.002")
        check(latestPath.get() == "/router/chat/completions" && latest.get()["max_tokens"].asInt == 80)
        check(latest.get()["reasoning"].asJsonObject["effort"].asString == "low")
        check(latest.get()["provider"].asJsonObject["require_parameters"].asBoolean)
        Client.stream(config.target(true), routerKey, turns, citedJson = true)
        check(latest.get()["reasoning"].asJsonObject["effort"].asString == "high" && latest.get().has("response_format"))
        check(requests.get() == 1 && generation.get() == 2)
        println("PASS one OpenRouter credential, user-scoped catalog, independent fill/chat effort, strict output, cap and returned charge")
        generationStatus.set(403)
        val denied = runCatching { Client.stream(config.target(false), routerKey, fill = fill) }.exceptionOrNull()
        check(denied is ServiceProblem && denied.status == 403 && !denied.message.orEmpty().contains("FAKE_CREDENTIAL"))
        accountModels.set("""{"data":[]}""")
        generationStatus.set(200)
        check(runCatching { Client.stream(config.target(false), routerKey, fill = fill) }.exceptionOrNull() is ServiceProblem)
        check(requests.get() == 2 && generation.get() == 3 && fallback.get() == 0)
        for (status in listOf(401, 403, 429, 500)) {
            accountStatus.set(status)
            val error = runCatching { Catalog.list(endpoint, routerKey, true) }.exceptionOrNull()
            check(error is ServiceProblem && error.status == status && !error.message.orEmpty().contains("FAKE_CREDENTIAL"))
            check(fallback.get() == 0)
        }
        for (status in listOf(404, 405, 501)) {
            accountStatus.set(status)
            val model = Catalog.list(endpoint, routerKey, true).single()
            check(model.publicCatalog && model.description().contains("权限未核实"))
            check(runCatching { Client.stream(endpoint, routerKey, turns, citedJson = true) }.exceptionOrNull() is ServiceProblem)
        }
        check(fallback.get() == 3 && generation.get() == 3)
        println("PASS 403 invalidates the key slot, no retry, no public result after empty/401/403/429/500, marked public on 404/405/501")
        accountStatus.set(200)
        accountModels.set(catalog.replace("\"low\",", ""))
        check(Catalog.list(endpoint, routerKey, true).single().effortLevels == listOf(Effort.HIGH, Effort.NONE))
        check(runCatching { Client.stream(config.target(false), routerKey, fill = fill) }.exceptionOrNull() is ServiceProblem)
        check(generation.get() == 3)
        val blocked = ServiceProblem("dispatch blocked")
        val rejected = runCatching { Client.stream(endpoint, routerKey, turns, beforeDispatch = {
            check(it?.id == info.id)
            dispatches++
            throw blocked
        }) }.exceptionOrNull()
        check(rejected === blocked && dispatches == 2 && generation.get() == 3)
        val cancelled = async {
            Client.stream(endpoint, routerKey, turns, beforeDispatch = { currentCoroutineContext().cancel() })
        }
        check(runCatching { cancelled.await() }.exceptionOrNull() is CancellationException && generation.get() == 3)
        generationStatus.set(429)
        repeat(2) {
            val error = runCatching {
                Client.stream(endpoint, routerKey, turns, beforeDispatch = { dispatches++ })
            }.exceptionOrNull()
            check(error is ServiceProblem && error.status == 429)
        }
        check(dispatches == 3 && generation.get() == 4)
        generationStatus.set(200)
        println("PASS stale effort, blocked or cancelled dispatch, current model and cooldown without dispatch")
        val open = Endpoint(Backend.COMPATIBLE, Backend.COMPATIBLE.base, "gpt-5.5-pro", "chat")
        val pro = Client.stream(open, routerKey, turns)
        check(pro.text == "pro" && pro.usage == Usage(10, 1))
        check(!latest.get()["stream"].asBoolean && !latest.get()["store"].asBoolean)
        val codex = Client.stream(open.copy(model = "gpt-5.3-codex"), routerKey, turns)
        check(codex.text == "codex" && codex.usage == Usage(100, 7, 23))
        check(latest.get()["stream"].asBoolean && !latest.get()["store"].asBoolean && accept.get() == "text/event-stream")
        val gpt = Client.stream(open.copy(model = "gpt-6.3-astra"), routerKey, fill = fill)
        check(gpt.text == "x" && gpt.usage == Usage(100, 2, 50, 40) && gpt.reported == null)
        check(latestPath.get() == "/openai/chat/completions" && latest.get().has("stream_options") && latest.get()["reasoning_effort"].asString == "low")
        println("PASS official OpenAI chat fill, Responses SSE and GPT-5.5 Pro synchronous response")
        val ds = Config().target(false)
        val native = Client.stream(ds, routerKey, fill = fill)
        check(native.text == "b" && native.usage == Usage(50, 1, 42))
        check(latestPath.get() == "/deepseek/beta/completions" && latest.get().has("stream_options") && latest.get().has("suffix") && !latest.get().has("thinking"))
        println("PASS DeepSeek native FIM usage")
    } finally { server.stop(0) }
}
