package sandbox

import com.google.gson.Gson
import dev.luke.assistant.*
import java.security.MessageDigest
import java.util.HexFormat

internal data class Proof(val reused: Int, val first: Int?, val digests: List<String>)

private data class Frame(val model: String, val effort: Effort, val turns: List<Turn>, val limit: Int)

// Only the current task's branches share memory. Never serialize the tape or the credential.
internal class Tape(private val shared: Int = 0) : RequestReplay {
    private val frames = mutableListOf<Pair<Frame, Reply>>()
    private var pending: Frame? = null
    private var replayed = 0
    private var first: Int? = null
    val opportunity get() = first

    fun fork(length: Int): Tape {
        require(length in 1..frames.size)
        return Tape(length).also { it.frames.addAll(frames.take(length)) }
    }

    override fun lookup(model: String, effort: Effort, turns: List<Turn>, outputLimit: Int): Reply? {
        val input = Frame(model, effort, turns.toList(), outputLimit)
        if (replayed < shared) {
            val (saved, reply) = frames[replayed++]
            check(saved == input) { "Replay diverged before the branch" }
            return reply
        }
        pending = input
        return null
    }

    override fun record(reply: Reply) {
        frames += checkNotNull(pending) to reply
        pending = null
    }

    override fun opportunity(round: Int) {
        if (first == null) first = round
    }

    fun proof(): Proof {
        val gson = Gson()
        val hash = MessageDigest.getInstance("SHA-256")
        return Proof(replayed, first, frames.map {
            HexFormat.of().formatHex(hash.digest(gson.toJson(it).toByteArray()))
        })
    }
}
