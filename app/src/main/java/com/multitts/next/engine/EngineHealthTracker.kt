package com.multitts.next.engine

import com.multitts.next.model.EngineKey
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal class EngineHealthTracker(private val nowMillis: () -> Long = {
    TimeUnit.NANOSECONDS.toMillis(System.nanoTime())
}) {
    data class Cooldown(val seconds: Long, val reason: String)
    data class Health(val failures: Int, val reason: String, val coolUntil: Long, val upstream: Boolean)
    class CoolingException(name: String, remaining: Long) :
        IllegalStateException("引擎「$name」连续失败，冷却中（剩余 $remaining 秒），可在引擎页立即恢复")

    private val health = MutableStateFlow<Map<EngineKey, Health>>(emptyMap())
    val state = health.asStateFlow()
    private val generations = mutableMapOf<EngineKey, Any>()

    fun secondsLeft(value: Health?): Long {
        if (value == null || value.coolUntil == 0L) return 0
        return ((value.coolUntil - nowMillis()).coerceAtLeast(0) + 999) / 1000
    }

    fun secondsLeft(key: EngineKey) = secondsLeft(state.value[key])

    fun <T> run(key: EngineKey, name: String, synthesize: () -> T): T {
        val generation = synchronized(this) {
            val seconds = secondsLeft(key)
            if (seconds > 0) throw CoolingException(name, seconds)
            generations.getOrPut(key, ::Any)
        }
        return try {
            synthesize().also {
                clearCurrentHealth(key, generation)
            }
        } catch (error: IOException) {
            if (error is UpstreamException && error.status in 400..499 && error.status != 429) throw error
            synchronized(this) {
                if (generations[key] === generation) {
                    val existing = state.value[key]
                    if (secondsLeft(existing) == 0L) {
                        val upstream = error is UpstreamException && (error.status == 429 || error.status in 500..599)
                        val count = if (existing == null || existing.coolUntil != 0L || existing.upstream != upstream) {
                            1
                        } else existing.failures + 1
                        val reason = when (error) {
                            is UpstreamException -> "HTTP ${error.status} · ${error.summary}"
                            else -> httpRequestFailureMessage(error) ?: error.message?.takeIf(String::isNotBlank)
                                ?: "上游连接或响应异常"
                        }
                        val limit = if (upstream) 2 else 3
                        val until = if (count < limit) 0L else nowMillis() + if (upstream) 60_000L else 15_000L
                        health.value = state.value + (key to Health(count, reason, until, upstream))
                    }
                }
            }
            throw error
        }
    }

    @Synchronized
    private fun clearCurrentHealth(key: EngineKey, generation: Any) {
        if (generations[key] === generation) clearHealth(key)
    }

    @Synchronized
    fun reset(key: EngineKey) {
        generations.remove(key)
        clearHealth(key)
    }

    @Synchronized
    fun resetPack(packId: String) {
        generations.keys.removeAll { it.packId == packId }
        health.value = state.value.filterKeys { it.packId != packId }
    }

    private fun clearHealth(key: EngineKey) {
        if (key in state.value) health.value = state.value - key
    }

}
