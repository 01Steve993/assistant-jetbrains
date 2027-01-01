package sandbox

import dev.luke.assistant.*
import kotlinx.coroutines.runBlocking
import kotlin.system.exitProcess

// Kept separate from the evaluation runner so discovery changes do not alter the task fingerprint.
object VerifyModels {
    @JvmStatic fun main(args: Array<String>) {
        try {
            val key = System.getenv("CODETWILL_EVAL_KEY").orEmpty()
            val endpoint = Profile(Backend.OPENROUTER, Backend.OPENROUTER.base, "").endpoint("chat")
            println(runBlocking { Catalog.verify(endpoint, key, args.toList()) })
            exitProcess(0)
        } catch (ex: Exception) {
            System.err.println(problem(ex))
            exitProcess(1)
        }
    }
}
