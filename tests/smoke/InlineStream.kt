package sandbox

import com.google.gson.Gson
import com.intellij.codeInsight.inline.completion.InlineCompletionEvent
import com.intellij.credentialStore.CredentialAttributes
import com.intellij.credentialStore.Credentials
import com.intellij.ide.passwordSafe.PasswordSafe
import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.Editor
import com.sun.net.httpserver.HttpServer
import dev.luke.assistant.*
import kotlinx.coroutines.*
import java.net.InetSocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

// Keep the second line on the server until the IDE can consume the first.
internal suspend fun inlineStream(editor: Editor, measure: Boolean = false): List<Long> {
    val previous = settings()
    val offset = withContext(Dispatchers.EDT) { editor.caretModel.offset }
    val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    val profile = Profile(Backend.COMPATIBLE, "http://127.0.0.1:${server.address.port}/v1", "flow")
    val config = previous.copy(fill = profile, configured = true, dataConsent = true)
    val key = CredentialAttributes(config.target(false).keyId, "API key")
    val calls = AtomicInteger()
    val firstSeen = CountDownLatch(1)
    val beforeEnd = AtomicBoolean()
    server.createContext("/v1/completions") { exchange ->
        exchange.use {
            it.requestBody.readAllBytes()
            calls.incrementAndGet()
            it.responseHeaders.add("Content-Type", "text/event-stream")
            it.sendResponseHeaders(200, 0)
            fun write(text: String, finish: Boolean = false) {
                val end = if (finish) "\"stop\"" else "null"
                val line = "data: {\"choices\":[{\"text\":${Gson().toJson(text)},\"finish_reason\":$end}]}\n\n"
                it.responseBody.write(line.toByteArray())
                it.responseBody.flush()
            }
            if (measure) Thread.sleep(25)
            write("load(")
            write(")\r\n    rep")
            if (measure) Thread.sleep(240)
            else beforeEnd.set(firstSeen.await(2, TimeUnit.SECONDS))
            write("ort()", true)
        }
    }
    server.start()
    val owner = service<Settings>()
    val provider = InlineProvider()
    val elapsed = mutableListOf<Long>()
    try {
        PasswordSafe.instance.set(key, Credentials("API key", "simulated"), true)
        val count = if (measure) 30 else 1
        repeat(count) { sample ->
            owner.loadState(config.copy(fillTokenLimit = 192 + sample))
            val request = withContext(Dispatchers.EDT) {
                editor.caretModel.moveToOffset(editor.document.textLength)
                @Suppress("DEPRECATION")
                checkNotNull(InlineCompletionEvent.DirectCall(editor, editor.caretModel.currentCaret).toRequest())
            }
            val text = StringBuilder()
            val start = System.nanoTime()
            provider.getSuggestion(request).getVariants().single().elements.collect { item ->
                if (text.isEmpty()) {
                    elapsed += (System.nanoTime() - start) / 1000
                    if (item.text == "load()") firstSeen.countDown()
                }
                text.append(item.text)
            }
            check(text.toString() == "load()\n    report()") { "Stream assembled '$text'" }
        }
        check(calls.get() == count && elapsed.size == count)
        if (!measure) check(beforeEnd.get()) { "First complete line waited for the entire response" }
    } finally {
        server.stop(0)
        PasswordSafe.instance.set(key, null, true)
        owner.loadState(previous)
        withContext(Dispatchers.EDT) { editor.caretModel.moveToOffset(offset) }
    }
    return elapsed
}
