package com.multitts.next.engine

import java.util.concurrent.atomic.AtomicInteger

internal class CloudKeyRing {
    private val cursor = AtomicInteger()

    fun <T> run(
        keys: List<String>,
        deadline: OnlineDeadline,
        execute: (String?, Int) -> T
    ): T {
        if (keys.isEmpty()) return execute(null, 0)
        val start = Math.floorMod(cursor.getAndIncrement(), keys.size)
        for (offset in keys.indices) {
            deadline.remainingMillis()
            val index = (start + offset) % keys.size
            try {
                return execute(keys[index], index + 1)
            } catch (error: UpstreamException) {
                if (offset == keys.lastIndex || !canSwitch(error.status)) throw error
            }
        }
        error("没有可用的 API Key")
    }

    private fun canSwitch(status: Int) = status in 500..599 || status in setOf(401, 403, 429)
}
