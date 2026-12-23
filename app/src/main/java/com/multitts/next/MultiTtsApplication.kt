package com.multitts.next

import android.app.Application
import com.multitts.next.data.storage.VoiceStore
import com.multitts.next.data.storage.toRuntimeSnapshot
import com.multitts.next.engine.TtsRuntimeHub

class MultiTtsApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        bindVoiceStore(this, VoiceStore.get(this))
    }
}

internal fun bindVoiceStore(context: android.content.Context, store: VoiceStore) {
    TtsRuntimeHub.init(context)
    TtsRuntimeHub.bindSnapshots(
        current = { store.state.value?.toRuntimeSnapshot() },
        load = { store.snapshot().toRuntimeSnapshot() }
    )
    store.onPackChanged = TtsRuntimeHub.engineHealth::resetPack
    store.onEngineChanged = TtsRuntimeHub.engineHealth::reset
}
