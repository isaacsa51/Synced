package com.serranoie.app.synced.media

import android.content.ComponentName
import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.SystemClock

class NowPlaying(
    context: Context,
    private val listener: ComponentName,
    private val handler: Handler,
    private val onMetadata: (MediaMetadata?) -> Unit,
    private val onPlayback: (PlaybackState?) -> Unit,
) {
    private val sessions = context.getSystemService(MediaSessionManager::class.java)
    private var controller: MediaController? = null

    /**
     * Every active session, not just the followed one: a paused app can start playing without the session list
     * changing, and only its own callback says so.
     */
    private var watched: List<Pair<MediaController, MediaController.Callback>> = emptyList()

    private val sessionsChanged = MediaSessionManager.OnActiveSessionsChangedListener { watch(it.orEmpty()) }

    fun start(): Boolean {
        stop()
        try {
            sessions.addOnActiveSessionsChangedListener(sessionsChanged, listener, handler)
        } catch (_: SecurityException) {
            return false
        }
        refresh()
        return true
    }

    fun stop() {
        try {
            sessions.removeOnActiveSessionsChangedListener(sessionsChanged)
        } catch (_: Exception) {
        }
        unwatch()
        controller = null
    }

    private fun refresh() {
        val active = try {
            sessions.getActiveSessions(listener)
        } catch (_: SecurityException) {
            null
        }
        watch(active.orEmpty())
    }

    private fun unwatch() {
        watched.forEach { (c, cb) -> c.unregisterCallback(cb) }
        watched = emptyList()
    }

    private fun watch(active: List<MediaController>) {
        unwatch()
        watched = active.map { c ->
            val cb = object : MediaController.Callback() {
                override fun onMetadataChanged(metadata: MediaMetadata?) {
                    if (c.isFollowed()) onMetadata(metadata)
                }

                override fun onPlaybackStateChanged(state: PlaybackState?) {
                    if (c.isFollowed()) onPlayback(state)
                    pick()
                }

                override fun onSessionDestroyed() = refresh()
            }
            c.registerCallback(cb, handler)
            c to cb
        }
        pick()
    }

    private fun pick() {
        val active = watched.map { it.first }
        fun MediaController.playing() = playbackState?.state == PlaybackState.STATE_PLAYING
        val next = active.firstOrNull { it.isFollowed() && it.playing() }
            ?: active.firstOrNull { it.playing() }
            ?: active.firstOrNull { it.isFollowed() }
            ?: active.firstOrNull()
        if (next?.sessionToken == controller?.sessionToken) return
        controller = next
        onPlayback(next?.playbackState)
        onMetadata(next?.metadata)
    }

    private fun MediaController.isFollowed() = sessionToken == controller?.sessionToken
}

fun PlaybackState?.positionNow(): Long {
    this ?: return 0
    if (state != PlaybackState.STATE_PLAYING) return position
    return position + ((SystemClock.elapsedRealtime() - lastPositionUpdateTime) * playbackSpeed).toLong()
}

val MediaMetadata.art
    get() = getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART) ?: getBitmap(MediaMetadata.METADATA_KEY_ART)
