package com.carmusic.player.ui.player

import androidx.media3.common.Player
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.carmusic.player.PlayerHolder

/**
 * 背景播放服務。
 * 使用與畫面相同的 ExoPlayer，所以：
 *  - App 被切到背景 / 畫面關閉，音樂仍繼續播放
 *  - 方向盤 / 藍牙的上一首、下一首、播放暫停由 MediaSession 直接處理
 */
class MusicService : MediaSessionService() {

    private var mediaSession: MediaSession? = null

    override fun onCreate() {
        super.onCreate()
        mediaSession = MediaSession.Builder(this, PlayerHolder.get(this)).build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = mediaSession

    override fun onTaskRemoved(rootIntent: android.content.Intent?) {
        PlayerHolder.saveState(this)
        val p = PlayerHolder.get(this)
        // 沒在播放就結束服務；播放中則繼續背景播放
        if (!p.playWhenReady || p.mediaItemCount == 0 || p.playbackState == Player.STATE_ENDED) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        PlayerHolder.saveState(this)
        mediaSession?.release()   // 只釋放 session；播放器由 PlayerHolder 持有
        mediaSession = null
        super.onDestroy()
    }
}
