package com.carmusic.player

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.carmusic.player.data.model.Song

/**
 * 全 App 共用的唯一播放器。
 * 由 MusicService 的 MediaSession 與畫面(ViewModel)共同使用，
 * 因此離開畫面不會中斷播放，回來時也能接上同一個播放進度。
 */
object PlayerHolder {

    private const val PREFS = "car_music_prefs"
    private const val K_ID = "last_song_id"
    private const val K_INDEX = "last_index"
    private const val K_POS = "last_position"
    private const val K_PLAYING = "last_playing"
    private const val K_REPEAT = "mode_repeat"
    private const val K_SHUFFLE = "mode_shuffle"

    private var player: ExoPlayer? = null
    private val handler = Handler(Looper.getMainLooper())

    fun get(context: Context): ExoPlayer {
        player?.let { return it }
        val app = context.applicationContext
        val p = ExoPlayer.Builder(app)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                true
            )
            .setHandleAudioBecomingNoisy(true)
            .build()

        // 還原上次的播放模式
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        p.repeatMode = prefs.getInt(K_REPEAT, Player.REPEAT_MODE_ALL)
        p.shuffleModeEnabled = prefs.getBoolean(K_SHUFFLE, false)

        // 狀態變化時存檔（不依賴畫面是否存在）
        p.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                saveState(app, p)
                if (isPlaying) scheduleSave(app, p) else handler.removeCallbacksAndMessages(null)
            }
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                PlaylistHolder.currentIndex = p.currentMediaItemIndex
                saveState(app, p)
            }
            override fun onRepeatModeChanged(repeatMode: Int) {
                prefs.edit().putInt(K_REPEAT, repeatMode).apply()
            }
            override fun onShuffleModeEnabledChanged(enabled: Boolean) {
                prefs.edit().putBoolean(K_SHUFFLE, enabled).apply()
            }
        })
        player = p
        return p
    }

    private fun scheduleSave(app: Context, p: ExoPlayer) {
        handler.removeCallbacksAndMessages(null)
        handler.postDelayed({
            saveState(app, p)
            if (p.isPlaying) scheduleSave(app, p)
        }, 3000L)
    }

    /** 目前播放器是否已有佇列（行程仍存活、背景播放中的情況） */
    fun hasQueue(context: Context): Boolean = get(context).mediaItemCount > 0

    /** 把歌曲清單設為播放佇列並開始播放 */
    fun setQueue(context: Context, songs: List<Song>, startIndex: Int, startPositionMs: Long = 0L, play: Boolean = true) {
        val p = get(context)
        PlaylistHolder.songs = songs
        PlaylistHolder.currentIndex = startIndex
        p.setMediaItems(songs.map { toMediaItem(it) }, startIndex, startPositionMs)
        p.prepare()
        p.playWhenReady = play
    }

    private fun toMediaItem(s: Song): MediaItem =
        MediaItem.Builder()
            .setMediaId(s.id.toString())
            .setUri(s.uri)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(s.title)
                    .setArtist(s.artist)
                    .setAlbumTitle(s.album)
                    .setArtworkUri(s.albumArtUri)
                    .build()
            )
            .build()

    fun saveState(context: Context, p: ExoPlayer = get(context)) {
        if (p.mediaItemCount == 0) return
        val id = p.currentMediaItem?.mediaId?.toLongOrNull() ?: return
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putLong(K_ID, id)
            .putInt(K_INDEX, p.currentMediaItemIndex)
            .putLong(K_POS, p.currentPosition)
            .putBoolean(K_PLAYING, p.playWhenReady)
            .apply()
    }

    data class LastState(val songId: Long, val index: Int, val positionMs: Long, val wasPlaying: Boolean)

    fun loadLastState(context: Context): LastState? {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val id = prefs.getLong(K_ID, -1L)
        if (id == -1L) return null
        return LastState(id, prefs.getInt(K_INDEX, 0), prefs.getLong(K_POS, 0L), prefs.getBoolean(K_PLAYING, false))
    }
}
