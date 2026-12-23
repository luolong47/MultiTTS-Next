package com.multitts.next.engine

import com.multitts.next.model.RoleProfile
import com.multitts.next.model.RoleRule

internal object RoleRouter {
    class Session {
        private var memory = Memory()

        @Synchronized
        internal fun snapshot() = memory

        @Synchronized
        internal fun commit(update: Update): Boolean {
            if (memory !== update.previous) return false
            memory = update.next
            return true
        }

        @Synchronized
        fun reset() { memory = Memory() }
    }

    class Sessions<K : Any> {
        private val sessions = LinkedHashMap<K, Session>(16, 0.75f, true)

        @Synchronized
        fun forChannel(channel: K?): Session {
            if (channel == null) return Session()
            return sessions.getOrPut(channel, ::Session).also {
                if (sessions.size > 64) sessions.remove(sessions.keys.first())
            }
        }

        @Synchronized
        fun reset(channel: K) { sessions.remove(channel)?.reset() }

        @Synchronized
        fun clear() {
            sessions.values.forEach(Session::reset)
            sessions.clear()
        }
    }

    internal data class Memory(
        val profileId: String? = null,
        val revision: Long = 0,
        var lastTime: Long = 0,
        var first: String? = null,
        var last: String? = null,
        var openQuote: Char? = null,
        var openSpeaker: String? = null
    ) {
        fun clear() {
            first = null
            last = null
            closeQuote()
        }

        fun closeQuote() {
            openQuote = null
            openSpeaker = null
        }

        fun remember(id: String, explicit: Boolean) {
            if (explicit && first != null && id != first && id != last) clear()
            if (last != id) {
                first = last
                last = id
            }
        }
    }

    data class Routed(val text: String, val dialogue: Boolean, val role: RoleRule? = null, val turnEnded: Boolean = false)
    internal data class Update(val previous: Memory, val next: Memory)
    internal data class Preview(val segments: List<Routed>, val update: Update)

    private data class Match(val role: RoleRule, val end: Int)
    private val chapter = Regex(
        """^(?:第\s*[\p{L}\p{N}]{1,12}\s*[章回节](?:\s*.*)?|Chapter\s+[0-9]+\b.*|\*{3,})$""",
        RegexOption.IGNORE_CASE
    )

    fun preview(
        text: String,
        roles: List<RoleRule>,
        profileId: String,
        filter: Boolean,
        remember: Boolean,
        session: Session,
        nowMillis: Long = System.nanoTime() / 1_000_000,
        revision: Long = 0,
        isAvailable: (RoleRule) -> Boolean
    ): Preview {
        val previous = session.snapshot()
        val memory = previous.takeIf {
            remember && it.profileId == profileId && it.revision == revision && nowMillis - it.lastTime in 0..60_000
        }?.copy() ?: Memory(profileId, revision)
        if (chapter.matches(text.lineSequence().firstOrNull { it.isNotBlank() }?.trim().orEmpty())) memory.clear()
        val effective = roles.filter { it.profileId == profileId || it.profileId == RoleProfile.GLOBAL_ID }
            .sortedWith(compareBy<RoleRule>({ it.profileId != profileId }, { it.position }, { it.id }))
        val names = buildMap {
            for (role in effective) for (name in listOf(role.name) + role.aliases) {
                if (name.isNotBlank() && name !in this) put(name, role)
            }
        }
        val byId = effective.associateBy(RoleRule::id)
        val namesByInitial = names.entries.sortedByDescending { it.key.length }.groupBy { it.key.first() }
        val segments = DialogueSplitter.segments(text, filter, memory.openQuote)
        if (memory.openQuote != null && segments.firstOrNull()?.continuation != true && text.isNotBlank()) {
            memory.closeQuote()
        }
        val output = segments.mapIndexedNotNull { index, segment ->
            if (segment.continuation && segment.text.isBlank()) {
                memory.closeQuote()
                null
            } else if (!segment.dialogue) {
                if (isBoundary(segment.text) || segment.text.trim().codePointCount(0, segment.text.trim().length) > 80) {
                    memory.clear()
                }
                Routed(segment.text, false)
            } else {
                val marker = stripMarkers(segment.text, names)
                val before = segments.getOrNull(index - 1)?.takeUnless { it.dialogue || isBoundary(it.text) }
                    ?.text?.trimEnd()?.takeLast(64).orEmpty()
                val nextNarration = segments.getOrNull(index + 1)?.takeUnless { it.dialogue || isBoundary(it.text) }
                    ?.text?.trim()
                val introducesNext = segments.getOrNull(index + 2)?.dialogue == true &&
                    nextNarration?.lastOrNull()?.let { it in "：:" } == true &&
                    nextNarration.none { it in SpeechCues.sentenceEnds }
                val after = if (introducesNext) "" else nextNarration?.take(64).orEmpty()
                val prior = before.substringAfterLastBoundary()
                val following = after.substringBeforeFirstBoundary()
                val continued = memory.openSpeaker?.let(byId::get).takeIf { segment.continuation }
                val contextual = attributed(prior, namesByInitial, beforeQuote = true)
                    ?: attributed(following, namesByInitial, beforeQuote = false)
                val mentioned = if (contextual == null && continued == null) {
                    val adjacent = matches(prior, namesByInitial) + matches(following, namesByInitial)
                    adjacent.map { it.role }.distinctBy(RoleRule::id).singleOrNull()
                } else null
                val guessed = (memory.first ?: memory.last)?.let(byId::get)
                val matched = marker.second ?: continued ?: contextual ?: mentioned ?: guessed.takeUnless { segment.continuation }
                val role = matched?.takeIf { it.enabled && isAvailable(it) }
                if (remember) {
                    val explicit = marker.second ?: contextual ?: mentioned
                    if (marker.first.isNotBlank()) {
                        if (role != null) memory.remember(role.id, explicit?.id == role.id)
                        else if (explicit != null && explicit.id != memory.first && explicit.id != memory.last) memory.clear()
                    }
                    memory.openQuote = segment.openQuote
                    memory.openSpeaker = role?.id.takeIf { segment.openQuote != null }
                }
                Routed(marker.first, true, role, turnEnded = segment.openQuote == null)
            }
        }
        memory.lastTime = nowMillis
        return Preview(output, Update(previous, memory))
    }

    private fun isBoundary(text: String) = text.lineSequence().any { chapter.matches(it.trim()) }

    private fun String.substringAfterLastBoundary(): String =
        substring(indexOfLast { it in SpeechCues.sentenceEnds } + 1)

    private fun String.substringBeforeFirstBoundary(): String = takeWhile { it !in SpeechCues.sentenceEnds }

    private fun attributed(window: String, names: Map<Char, List<Map.Entry<String, RoleRule>>>, beforeQuote: Boolean): RoleRule? {
        val hits = matches(window, names)
        val indices = if (beforeQuote) window.indices.reversed() else window.indices
        for (index in indices) {
            val verb = SpeechCues.verbs.firstOrNull { window.startsWith(it, index) } ?: continue
            if (verb.length == 1 && window.getOrNull(index + 1)?.let { it !in "：:，, \t”」』\"" } == true) continue
            val hit = hits.lastOrNull { it.end <= index } ?: continue
            val distance = index - hit.end
            if (distance <= 12 && (hit.end until index).none { window[it] in "，,、；;" }) return hit.role
        }
        return null
    }

    private fun matches(window: String, names: Map<Char, List<Map.Entry<String, RoleRule>>>): List<Match> = buildList {
        var index = 0
        while (index < window.length) {
            val match = names[window[index]]?.firstOrNull { window.startsWith(it.key, index) }
            if (match == null) index++ else {
                index += match.key.length
                add(Match(match.value, index))
            }
        }
    }

    private fun stripMarkers(text: String, names: Map<String, RoleRule>): Pair<String, RoleRule?> {
        val output = StringBuilder(text.length)
        var start = 0
        var role: RoleRule? = null
        while (true) {
            val open = text.indexOf("<<", start)
            val close = if (open < 0) -1 else text.indexOf(">>", open + 2)
            if (close < 0) break
            output.append(text, start, open)
            if (role == null) role = names[text.substring(open + 2, close).trim()]
            start = close + 2
        }
        output.append(text, start, text.length)
        return output.toString() to role
    }
}
