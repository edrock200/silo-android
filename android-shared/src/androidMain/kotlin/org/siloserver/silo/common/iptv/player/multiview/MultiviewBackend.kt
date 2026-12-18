package org.siloserver.silo.common.iptv.player.multiview

import androidx.media3.common.Player
import kotlinx.coroutines.flow.Flow

enum class MultiviewTileEventKind { BUFFERING, PLAYING, ENDED, ERROR, SIZE }

class MultiviewTileEvent(
    val id: Int,
    val kind: MultiviewTileEventKind,
    val width: Int? = null,
    val height: Int? = null,
    /** The player's error code name (never a message: those can quote the stream address). */
    val code: String? = null,
)

/**
 * The players behind the multiview boxes, one per box (port of Plezilo's
 * `MultiviewBackend`). Called on the main thread.
 */
interface MultiviewBackend {
    val events: Flow<MultiviewTileEvent>

    /** A new player whose video is capped at [maxWidth]×[maxHeight]; returns its id. */
    suspend fun create(maxWidth: Int, maxHeight: Int): Int
    suspend fun open(id: Int, url: String, headers: Map<String, String>)
    suspend fun stop(id: Int)
    suspend fun setVolume(id: Int, volume: Float)
    suspend fun setMaxVideoSize(id: Int, width: Int, height: Int)
    suspend fun dispose(id: Int)
    suspend fun disposeAll()

    /** The player to draw for [id] (null in tests or once disposed). */
    fun playerOf(id: Int): Player? = null
}
