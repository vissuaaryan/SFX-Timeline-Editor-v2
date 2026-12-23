package com.vishal.sfxeditor.data

import android.content.Context
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import java.io.File

class AudioPreviewController(context: Context) {

    private val appContext = context.applicationContext

    val player: ExoPlayer = ExoPlayer.Builder(appContext).build()

    var currentAssetId: String? = null
        private set

    var onPlaybackStateChanged: ((Boolean) -> Unit)? = null

    init {
        player.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                onPlaybackStateChanged?.invoke(isPlaying)
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED) {
                    onPlaybackStateChanged?.invoke(false)
                }
            }
        })
    }

    fun play(asset: AudioAssetEntity): Boolean {
        val file = File(appContext.filesDir, asset.relativePath)
        if (!file.exists() || !file.isFile) {
            return false
        }
        return playUri(asset.id, Uri.fromFile(file))
    }

    fun playUri(keyId: String, uri: Uri): Boolean {
        return try {
            if (currentAssetId == keyId) {
                if (player.playbackState == Player.STATE_ENDED ||
                    player.currentPosition >= (player.duration - 50L).coerceAtLeast(0L)
                ) {
                    player.seekTo(0L)
                }
                if (player.playbackState == Player.STATE_IDLE) {
                    player.setMediaItem(MediaItem.fromUri(uri))
                    player.prepare()
                }
                player.play()
                return true
            }

            currentAssetId = keyId
            player.setMediaItem(MediaItem.fromUri(uri))
            player.prepare()
            player.seekTo(0L)
            player.play()
            true
        } catch (_: Exception) {
            false
        }
    }

    fun pause() {
        player.pause()
    }

    fun stop() {
        player.stop()
        currentAssetId = null
    }

    fun release() {
        player.release()
        currentAssetId = null
    }
}
