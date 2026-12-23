package com.multitts.next.engine

import com.multitts.next.model.VoicePoolGroup
import kotlin.random.Random

internal object VoicePoolDraw {
    fun pick(
        pool: VoicePoolGroup,
        available: Set<String>,
        usage: Map<String, Int>,
        previous: String? = null,
        random: Random = Random.Default
    ): String? {
        val members = pool.members.asSequence().filter { it.enabled && it.speakerId in available }
            .map { it.speakerId }.distinct().toList()
        val candidates = members.filter { it != previous }.ifEmpty { members }
        val least = candidates.minOfOrNull { usage[it] ?: 0 } ?: return null
        return candidates.filter { (usage[it] ?: 0) == least }.random(random)
    }
}
