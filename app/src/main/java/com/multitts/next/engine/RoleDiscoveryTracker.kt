package com.multitts.next.engine

import com.multitts.next.model.AppSettings
import com.multitts.next.model.RoleRule
import com.multitts.next.model.RoleProfile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select

internal data class DiscoveredRole(val name: String, val count: Int)

internal interface RoleDiscoveryCatalog {
    val settings: AppSettings
    val roleProfiles: List<RoleProfile>
    val roles: List<RoleRule>
}

internal class RoleDiscoveryTracker(
    scope: CoroutineScope,
    private val snapshots: StateFlow<RoleDiscoveryCatalog?>,
    private val autoBind: suspend (String, List<DiscoveredRole>) -> Unit,
    private val nowMillis: () -> Long = { System.nanoTime() / 1_000_000 }
) {
    private data class Fragment(val profileId: String, val text: String, val length: Int)
    private data class Window(var text: String = "", var added: Int = 0, var lastScan: Long? = null)

    private val fragments = Channel<Fragment>(capacity = 8, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    private val catalogChanged = Channel<Unit>(Channel.CONFLATED)
    private val windows = mutableMapOf<String, Window>()
    private val ignored = MutableStateFlow<Map<String, Set<String>>>(emptyMap())
    private val candidates = MutableStateFlow<Map<String, List<DiscoveredRole>>>(emptyMap())
    val pending = candidates.asStateFlow()

    init {
        scope.launch { snapshots.collect { catalogChanged.trySend(Unit) } }
        scope.launch {
            while (true) {
                select<Unit> {
                    catalogChanged.onReceive { reconcile() }
                    fragments.onReceive { scan(it) }
                }
            }
        }
    }

    fun offer(profileId: String, text: String) {
        val current = snapshots.value ?: return
        if (current.settings.autoDiscoverRolesEnabled && current.settings.dialogueSplitEnabled && text.isNotEmpty()) {
            fragments.trySend(Fragment(profileId, text.takeLast(WINDOW_CHARS), text.length))
        }
    }

    fun ignore(profileId: String, names: List<String>) {
        if (names.isEmpty()) return
        ignored.update { it + (profileId to (it[profileId].orEmpty() + names)) }
        catalogChanged.trySend(Unit)
    }

    fun ignoredNames(profileId: String): Set<String> = ignored.value[profileId].orEmpty()

    private fun reconcile() {
        val current = snapshots.value ?: return
        val profiles = current.roleProfiles.mapTo(hashSetOf(), RoleProfile::id)
        windows.keys.retainAll(profiles)
        if (!current.settings.autoDiscoverRolesEnabled || !current.settings.dialogueSplitEnabled) windows.clear()
        ignored.update { it.filterKeys(profiles::contains) }
        candidates.value = buildMap {
            for ((profileId, roles) in candidates.value) {
                if (profileId !in profiles) continue
                val known = current.discoveryRoleNames(profileId)
                val hidden = ignoredNames(profileId)
                val remaining = roles.filter { it.name !in known && it.name !in hidden }
                if (remaining.isNotEmpty()) put(profileId, remaining)
            }
        }
    }

    private suspend fun scan(fragment: Fragment) {
        val (profileId, text, length) = fragment
        val current = snapshots.value ?: return
        if (!current.settings.autoDiscoverRolesEnabled || !current.settings.dialogueSplitEnabled ||
            current.roleProfiles.none { it.id == profileId }) return

        val window = windows.getOrPut(profileId, ::Window)
        window.text = (window.text + '\n' + text).takeLast(WINDOW_CHARS)
        window.added = (window.added + length.coerceAtMost(SCAN_CHARS)).coerceAtMost(SCAN_CHARS)
        val now = nowMillis()
        if (window.added < SCAN_CHARS || window.lastScan?.let { now - it < SCAN_INTERVAL_MS } == true) return
        window.added = 0
        window.lastScan = now

        val effectiveRoles = current.roles.filter { it.profileId == profileId || it.profileId == RoleProfile.GLOBAL_ID }
        val hidden = ignoredNames(profileId)
        val found = SpeakerExtractor.extract(window.text, effectiveRoles).candidates.asSequence()
            .filter { it.count >= 2 && it.name !in hidden }
            .take(MAX_PENDING)
            .map { DiscoveredRole(it.name, it.count) }
            .toList()
        if (found.isEmpty()) return

        if (current.settings.autoDiscoverAutoBind && current.settings.currentRoleProfileId == profileId) {
            try {
                autoBind(profileId, found)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                RuntimeLog.failure("RoleDiscovery", "自动加入角色失败", e)
            }
        }

        val latest = snapshots.value ?: return
        if (!latest.settings.autoDiscoverRolesEnabled || !latest.settings.dialogueSplitEnabled ||
            latest.roleProfiles.none { it.id == profileId }) return
        val known = latest.discoveryRoleNames(profileId)
        val latestHidden = ignoredNames(profileId)
        val updated = (found + candidates.value[profileId].orEmpty()).distinctBy(DiscoveredRole::name)
            .filter { it.name !in known && it.name !in latestHidden }
            .sortedByDescending(DiscoveredRole::count)
            .take(MAX_PENDING)
        candidates.value = if (updated.isEmpty()) candidates.value - profileId
            else candidates.value + (profileId to updated)
    }

    private companion object {
        const val WINDOW_CHARS = 4_000
        const val SCAN_CHARS = 400
        const val SCAN_INTERVAL_MS = 3_000L
        const val MAX_PENDING = 30
    }
}

internal fun RoleDiscoveryCatalog.discoveryRoleNames(profileId: String): Set<String> =
    roles.asSequence().filter { it.profileId == profileId || it.profileId == RoleProfile.GLOBAL_ID }
        .flatMap { sequenceOf(it.name) + it.aliases.asSequence() }
        .toSet()
