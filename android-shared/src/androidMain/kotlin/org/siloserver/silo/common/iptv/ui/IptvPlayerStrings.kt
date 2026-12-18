package org.siloserver.silo.common.iptv.ui

import android.content.Context
import org.siloserver.silo.common.R
import org.siloserver.silo.common.iptv.IptvError
import org.siloserver.silo.common.iptv.player.IptvPlayerMessage

/** User-facing text for the IPTV players' notices and failures (English, `fork_iptv_player_*`). */
object IptvPlayerStrings {
    fun message(context: Context, message: IptvPlayerMessage): String = when (message) {
        is IptvPlayerMessage.RecordingScheduled -> context.getString(R.string.fork_iptv_player_recordingScheduled, message.title)
        is IptvPlayerMessage.ReminderSet -> context.getString(R.string.fork_iptv_player_reminderSet, message.title)
        is IptvPlayerMessage.ReminderRemoved -> context.getString(R.string.fork_iptv_player_reminderRemoved, message.title)
        is IptvPlayerMessage.FavoriteChanged -> context.getString(
            if (message.added) R.string.fork_iptv_player_favoriteAdded else R.string.fork_iptv_player_favoriteRemoved,
            message.name,
        )
        is IptvPlayerMessage.NoChannelNumbered -> context.getString(R.string.fork_iptv_player_noNumber, message.digits)
        IptvPlayerMessage.NoProgramme -> context.getString(R.string.fork_iptv_player_noProgramme)
        IptvPlayerMessage.NoArchive -> context.getString(R.string.fork_iptv_player_noArchive)
        IptvPlayerMessage.ActionFailed -> context.getString(R.string.fork_iptv_player_actionFailed)
    }

    /** Why a channel or video could not be opened, or null to show only the headline. */
    fun error(context: Context, error: IptvError?): String? = when (error) {
        null -> null
        IptvError.LoginRefused -> context.getString(R.string.fork_iptv_player_errorLogin)
        IptvError.Timeout -> context.getString(R.string.fork_iptv_player_errorTimeout)
        is IptvError.Http -> context.getString(R.string.fork_iptv_player_errorHttp, error.status)
        is IptvError.Network -> context.getString(R.string.fork_iptv_player_errorNetwork)
        IptvError.FileNotFound -> context.getString(R.string.fork_iptv_player_recordingMissing)
        is IptvError.Invalid -> context.getString(R.string.fork_iptv_player_errorStream)
        else -> null
    }

    /** "12 min behind live" style duration. */
    fun behind(context: Context, behindMs: Long): String =
        context.getString(R.string.fork_iptv_player_behindLive, IptvGuideText.duration(behindMs))
}
