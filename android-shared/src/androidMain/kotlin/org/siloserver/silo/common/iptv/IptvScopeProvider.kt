package org.siloserver.silo.common.iptv

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import org.siloserver.silo.network.IdentityTransitionBarrier
import org.siloserver.silo.network.IdentityTransitionPhase
import org.siloserver.silo.network.ServerRegistry
import org.siloserver.silo.network.TokenManager

/** Where the active IPTV scope comes from (the provider below; a fixed flow in tests). */
interface IptvScopeSource {
    /** The active Silo profile's scope, or null while signed out / switching. */
    val scope: StateFlow<IptvScope?>
}

/**
 * The active Silo profile as an [IptvScope]: server id and profile id from
 * [TokenManager.snapshotCurrentScope], account id from
 * [ServerRegistry.activeAccountId]. Re-read on every
 * [IdentityTransitionBarrier] DID_CHANGE (sign-in, account, server or profile
 * switch) and when the active account changes; WILL_CHANGE clears it so
 * nothing of the old profile is shown during a switch.
 */
class IptvScopeProvider(
    private val tokens: TokenManager,
    private val registry: ServerRegistry,
    private val barrier: IdentityTransitionBarrier,
) : IptvScopeSource {
    private val _scope = MutableStateFlow<IptvScope?>(null)
    override val scope: StateFlow<IptvScope?> = _scope.asStateFlow()
    private var job: Job? = null

    @Synchronized
    fun start(scope: CoroutineScope) {
        if (job != null) return
        job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            registry.activeAccountId.onEach { refresh() }.launchIn(this)
            barrier.transitions
                .filter { it.affectsCurrentIdentity }
                .onStart { refresh() }
                .collect { transition ->
                    if (transition.phase == IdentityTransitionPhase.WILL_CHANGE) _scope.value = null else refresh()
                }
        }
    }

    /** Re-read the active profile now. */
    suspend fun refresh() {
        val snapshot = tokens.snapshotCurrentScope()
        val profileId = snapshot?.profileId
        val next = if (snapshot == null || profileId.isNullOrBlank()) {
            null
        } else {
            IptvScope(snapshot.serverId, registry.activeAccountId.value.orEmpty(), profileId)
        }
        if (_scope.value != next) _scope.value = next
    }
}
