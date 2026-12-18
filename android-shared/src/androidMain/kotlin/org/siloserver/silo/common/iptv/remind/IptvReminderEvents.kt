package org.siloserver.silo.common.iptv.remind

import android.content.Intent
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import org.siloserver.silo.common.iptv.IptvChannelRef
import org.siloserver.silo.common.iptv.IptvReminder

/**
 * What the reminder scheduler tells the UI.
 *
 * - [due]: a reminder whose programme starts now, to show as an in-app dialog
 *   ("Watch now"). Emitted on TV, and on a phone where notifications are off.
 *   Not replayed: collect it from the app's root while it runs.
 * - [openRequests]: the user tapped a reminder notification (phone); open the
 *   live player on that channel. Replays the last request until
 *   [consumeOpenRequest], so a screen that starts collecting after the
 *   activity was created still gets it.
 */
object IptvReminderEvents {
    private val _due = MutableSharedFlow<IptvReminder>(extraBufferCapacity = 8)
    val due: SharedFlow<IptvReminder> = _due.asSharedFlow()

    private val _openRequests = MutableSharedFlow<IptvChannelRef>(replay = 1, extraBufferCapacity = 1)
    val openRequests: SharedFlow<IptvChannelRef> = _openRequests.asSharedFlow()

    internal fun emitDue(reminder: IptvReminder) {
        _due.tryEmit(reminder)
    }

    fun requestOpen(ref: IptvChannelRef) {
        _openRequests.tryEmit(ref)
    }

    /** Call once the open request was handled (navigated), so it is not replayed. */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun consumeOpenRequest() = _openRequests.resetReplayCache()
}

/** The extras a reminder notification puts on the app's launch intent, and the hook that reads them. */
object IptvReminderIntents {
    const val EXTRA_IPTV_SOURCE = "org.siloserver.silo.iptv.EXTRA_IPTV_SOURCE"
    const val EXTRA_IPTV_CHANNEL = "org.siloserver.silo.iptv.EXTRA_IPTV_CHANNEL"

    /** Programme start, epoch seconds. */
    const val EXTRA_IPTV_START = "org.siloserver.silo.iptv.EXTRA_IPTV_START"

    /**
     * Phone `MainActivity.onCreate` (first creation only) and `onNewIntent`:
     * when [intent] came from a reminder notification, emit
     * [IptvReminderEvents.openRequests] and strip the extras. True when it did.
     */
    fun handle(intent: Intent?): Boolean {
        val sourceId = intent?.getStringExtra(EXTRA_IPTV_SOURCE) ?: return false
        val channelId = intent.getStringExtra(EXTRA_IPTV_CHANNEL) ?: return false
        intent.removeExtra(EXTRA_IPTV_SOURCE)
        intent.removeExtra(EXTRA_IPTV_CHANNEL)
        intent.removeExtra(EXTRA_IPTV_START)
        IptvReminderEvents.requestOpen(IptvChannelRef(sourceId, channelId))
        return true
    }
}
