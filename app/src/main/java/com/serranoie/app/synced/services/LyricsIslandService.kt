package com.serranoie.app.synced.services

import android.content.ComponentName
import android.graphics.Bitmap
import android.media.MediaMetadata
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.MotionEvent
import android.view.SurfaceControlViewHost
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Density
import com.sameerasw.island.sdk.HostInfo
import com.sameerasw.island.sdk.IslandHostHandle
import com.sameerasw.island.sdk.IslandPayload
import com.sameerasw.island.sdk.SurfaceRequest
import com.sameerasw.island.sdk.compose.ComposeIslandProviderService
import com.sameerasw.island.sdk.compose.islandSnapshot
import com.serranoie.app.synced.R
import com.serranoie.app.synced.SetupActivity
import com.serranoie.app.synced.island.IslandOption
import com.serranoie.app.synced.island.IslandOptions
import com.serranoie.app.synced.island.LYRICS_SURFACE
import com.serranoie.app.synced.island.accessPrompt
import com.serranoie.app.synced.island.lyricsAttachment
import com.serranoie.app.synced.lyrics.BeatEstimator
import com.serranoie.app.synced.lyrics.LyricLine
import com.serranoie.app.synced.lyrics.LyricTrack
import com.serranoie.app.synced.lyrics.LyricsRepository
import com.serranoie.app.synced.lyrics.Verse
import com.serranoie.app.synced.media.NowPlaying
import com.serranoie.app.synced.media.art
import com.serranoie.app.synced.media.positionNow
import com.serranoie.app.synced.media.vividColor
import com.serranoie.app.synced.ui.AccessCard
import com.serranoie.app.synced.ui.FreezeLog
import com.serranoie.app.synced.ui.LyricsCard
import java.util.concurrent.Executors

private const val TAG = "SyncedPulse"
private const val RETRY_DELAY_MS = 5_000L
private const val MAX_RETRIES = 3

class LyricsIslandService : ComposeIslandProviderService() {
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private val options by lazy { IslandOptions(this) }

    private val lines = mutableStateOf<List<LyricLine>>(emptyList())
    private val playback = mutableStateOf<PlaybackState?>(null)
    private val artColor = mutableStateOf<Int?>(null)
    private var verses: List<Verse> = emptyList()
    private var verse = -1 // wait for the second offset to start the sync pulse
    private val verseTick = Runnable { syncVerse() }
    private var art: Bitmap? = null

    @Volatile
    private var trackKey: String? = null
    private var lastMetadata: MediaMetadata? = null
    private var retriedKey: String? = null
    private var retries = 0
    private var title: String? = null
    private val needsAccess = mutableStateOf(false)

    private val nowPlaying by lazy {
        NowPlaying(
            context = this,
            listener = ComponentName(this, MediaAccessService::class.java),
            handler = main,
            onMetadata = ::load,
            onPlayback = {
                playback.value = it
                syncVerse()
            },
        )
    }

    override fun onAttached(host: IslandHostHandle, info: HostInfo) {
        MediaAccessService.onConnected = { main.post { start() } }
        main.post { start() }
    }

    override fun onInfoChanged(info: HostInfo) {
        main.post { publish() }
    }

    override fun onOptionChanged(key: String, checked: Boolean) {
        main.post { if (options.set(key, checked)) publish() }
    }

    override fun onHostDetached() {
        super.onHostDetached()
        MediaAccessService.onConnected = null
        main.post { stop() }
    }

    override fun onDestroy() {
        stop()
        io.shutdownNow()
        super.onDestroy()
    }

    override fun hasExpandedContent(itemKey: String) = itemKey == LYRICS_SURFACE

    // TODO: Delete! Shows whether a tap makes the host ask for a new surface.
    override fun onRequestSurface(
        itemKey: String,
        request: SurfaceRequest,
        deliver: (SurfaceControlViewHost.SurfacePackage?) -> Unit,
    ) {
        FreezeLog.log("surface request $itemKey ${request.widthPx}x${request.heightPx}")
        super.onRequestSurface(itemKey, request, deliver)
    }

    // TODO: Delete!
    override fun onReleaseSurface(itemKey: String) {
        FreezeLog.log("surface release $itemKey")
        super.onReleaseSurface(itemKey)
    }

    // TODO: Delete!
    override fun onSurfaceTouch(itemKey: String, event: MotionEvent) {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) FreezeLog.log("surface touch $itemKey")
        super.onSurfaceTouch(itemKey, event)
    }

    private fun start() {
        stop()
        needsAccess.value = false
        if (!SetupActivity.hasMediaAccess(this) || !nowPlaying.start()) {
            needsAccess.value = true
            show(emptyList())
        }
    }

    private fun stop() {
        nowPlaying.stop()
        trackKey = null
        lastMetadata = null
        title = null
        main.removeCallbacks(verseTick)
        verses = emptyList()
        verse = -1
        lines.value = emptyList()
        playback.value = null
        art = null
        artColor.value = null
    }

    private fun load(metadata: MediaMetadata?) {
        lastMetadata = metadata
        loadArtColor(metadata?.art)
        val track = metadata?.getString(MediaMetadata.METADATA_KEY_TITLE)
        val artist = metadata?.getString(MediaMetadata.METADATA_KEY_ARTIST)
            ?: metadata?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
        if (track.isNullOrBlank() || artist.isNullOrBlank()) {
            trackKey = null
            show(emptyList())
            return
        }
        val key = "$artist\u0000$track"
        if (key == trackKey) return
        if (key != retriedKey) retries = 0
        retriedKey = key
        trackKey = key
        title = track
        show(emptyList())
        val album = metadata.getString(MediaMetadata.METADATA_KEY_ALBUM)
        val durationSec = metadata.getLong(MediaMetadata.METADATA_KEY_DURATION) / 1000
        val query = LyricTrack(artist = artist, track = track, album = album, durationSec = durationSec)
        io.execute {
            val checkout = LyricsRepository.default.checkout(query) { trackKey == key }
            if (checkout == null) {
                main.post { retry(key, metadata) }
                return@execute
            }
            val result = checkout.lines
            val grid = BeatEstimator.estimate(result)
            val verses = grid?.let { BeatEstimator.verses(result, it) }.orEmpty()

            // TODO: Delete!
            Log.d(
                TAG,
                "estimate key=$key service=${checkout.service} cached=${checkout.fromCache} lines=${result.size} grid=$grid verses=${verses.size}",
            )
            main.post { if (trackKey == key) show(result, verses) }
        }
    }

    private fun retry(key: String, metadata: MediaMetadata) {
        if (trackKey != key || retries >= MAX_RETRIES) return
        val delay = RETRY_DELAY_MS shl retries
        retries++
        trackKey = null
        main.postDelayed(
            { if (trackKey == null && lastMetadata === metadata) load(metadata) },
            delay
        )
    }

    private fun loadArtColor(bitmap: Bitmap?) {
        if (bitmap === art) return
        art = bitmap
        artColor.value = null
        bitmap ?: return
        io.execute {
            val color = vividColor(bitmap)
            main.post { if (art === bitmap) artColor.value = color }
        }
    }

    private fun show(result: List<LyricLine>, verses: List<Verse> = emptyList()) {
        lines.value = result
        this.verses = verses
        syncVerse(force = true)
    }

    /**
     * Moves the pulse to the verse at the playback position and wakes up again when the next one starts. Runs on
     * every playback change too, so seeks and pauses pick the right verse.
     */
    private fun syncVerse(force: Boolean = false) {
        main.removeCallbacks(verseTick)
        val state = playback.value
        val position = state.positionNow()
        val index = verses.indexOfLast { it.startMs <= position }
        if (index != verse || force) {
            verse = index
            publish()
        }
        val next = verses.getOrNull(index + 1) ?: return
        if (state?.state != PlaybackState.STATE_PLAYING) return
        val speed = state.playbackSpeed.takeIf { it > 0f } ?: 1f
        main.postDelayed(verseTick, ((next.startMs - position) / speed).toLong().coerceAtLeast(0) + 1)
    }

    private fun publish() {
        val host = host ?: return

        // TODO: Delete!
        Log.d(
            TAG,
            "publish verse=$verse beat=${verses.getOrNull(verse)?.beat} pulse=${options[IslandOption.BEAT_PULSE]} lines=${lines.value.size}",
            Throwable("caller")
        )
        val attachments = when {
            hostInfo?.supportsAttachments != true -> emptyList()
            needsAccess.value -> listOf(lyricsAttachment(title = null, beat = null))
            lines.value.isEmpty() -> emptyList()
            else -> listOf(
                lyricsAttachment(
                    title,
                    verses.getOrNull(verse)?.beat?.takeIf { options[IslandOption.BEAT_PULSE] },
                    movingLights = options[IslandOption.MOVING_LIGHTS],
                )
            )
        }
        val payload = IslandPayload(
            items = if (needsAccess.value) listOf(accessPrompt(this)) else emptyList(),
            options = options.payload(),
            attachments = attachments,
        )
        try {
            host.publish(payload)
        } catch (_: Exception) {
        }
    }

    @Composable
    override fun ExpandedContent(itemKey: String) {
        val info = hostInfoState.value
        val base = LocalDensity.current
        val accent = artColor.value ?: info?.accent ?: 0xFFFFFFFF.toInt()
        val onHeightChanged = { height: Int -> host?.resize(itemKey, height); Unit }
        // TODO: Delete! The draw log tells whether the card still draws; the snapshot one, whether captures go out.
        val snapshot = Modifier
            .drawWithContent {
                drawContent()
                FreezeLog.every("draw", 1_000)
            }
            .islandSnapshot {
                FreezeLog.every("snapshot", 2_000) { "${it.width}x${it.height}" }
                host?.snapshot(itemKey, it)
            }
        CompositionLocalProvider(
            LocalDensity provides Density(
                base.density,
                info?.fontScale ?: base.fontScale
            )
        ) {
            if (needsAccess.value) {
                AccessCard(
                    text = stringResource(R.string.island_access_card),
                    onTap = { host?.openApp(itemKey) },
                    onHeightChanged = onHeightChanged,
                    modifier = snapshot,
                )
                return@CompositionLocalProvider
            }
            LyricsCard(
                lines = lines.value,
                playback = playback.value,
                powerSave = info?.powerSave == true,
                animate = options[IslandOption.LYRIC_ANIMATION],
                showPast = options[IslandOption.THREE_LINES],
                glowColor = Color(accent).takeIf { options[IslandOption.ACCENT_GLOW] },
                onHeightChanged = onHeightChanged,
                modifier = snapshot,
            )
        }
    }
}
