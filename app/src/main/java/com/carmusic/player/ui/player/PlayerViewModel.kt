package com.carmusic.player.ui.player

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.viewModelScope
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import com.carmusic.player.PlayerHolder
import com.carmusic.player.PlaylistHolder
import com.carmusic.player.data.model.LrcLine
import com.carmusic.player.data.model.Song
import com.carmusic.player.data.repository.LyricsRepository
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * 只是共用播放器的「遙控器」：ViewModel 被銷毀時不會釋放播放器，
 * 所以離開畫面後音樂不中斷，再回來會重新接上目前的歌曲與進度。
 */
class PlayerViewModel(private val app: Application) : AndroidViewModel(app) {

    val player = PlayerHolder.get(app)
    private val lyricsRepo = LyricsRepository(app)

    private val _song = MutableLiveData<Song?>()
    val song: LiveData<Song?> = _song
    private val _isPlaying = MutableLiveData(player.isPlaying)
    val isPlaying: LiveData<Boolean> = _isPlaying
    private val _position = MutableLiveData(0L)
    val position: LiveData<Long> = _position
    private val _duration = MutableLiveData(0L)
    val duration: LiveData<Long> = _duration
    private val _lyrics = MutableLiveData<List<LrcLine>>(emptyList())
    val lyrics: LiveData<List<LrcLine>> = _lyrics
    private val _lyricsStatus = MutableLiveData(LyricsStatus.Idle)
    val lyricsStatus: LiveData<LyricsStatus> = _lyricsStatus
    private val _playMode = MutableLiveData(currentMode())
    val playMode: LiveData<PlayMode> = _playMode

    enum class LyricsStatus { Idle, Loading, Found, NotFound, NoNetwork, Error }
    enum class PlayMode(val label: String) {
        SEQUENTIAL("順序播放"), REPEAT_ALL("列表循環"), REPEAT_ONE("單曲循環"), SHUFFLE("隨機播放")
    }

    private var progressJob: Job? = null
    private var lyricsJob: Job? = null

    private val listener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            _isPlaying.postValue(isPlaying)
            if (isPlaying) startProgressLoop() else stopProgressLoop()
        }
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) = syncSong()
        override fun onPlaybackStateChanged(state: Int) {
            if (state == Player.STATE_READY) _duration.postValue(player.duration.coerceAtLeast(0))
        }
        override fun onRepeatModeChanged(repeatMode: Int) { _playMode.postValue(currentMode()) }
        override fun onShuffleModeEnabledChanged(enabled: Boolean) { _playMode.postValue(currentMode()) }
    }

    init {
        player.addListener(listener)
        syncSong()
        _position.value = player.currentPosition
        _duration.value = player.duration.coerceAtLeast(0)
        if (player.isPlaying) startProgressLoop()
    }

    /** 依目前播放器的曲目更新畫面（回到 App 時也會呼叫） */
    fun syncSong() {
        if (player.mediaItemCount == 0) return
        val mediaId = player.currentMediaItem?.mediaId
        val list = PlaylistHolder.songs
        val song = list.getOrNull(player.currentMediaItemIndex)?.takeIf { it.id.toString() == mediaId }
            ?: list.firstOrNull { it.id.toString() == mediaId }
            ?: return
        PlaylistHolder.currentIndex = player.currentMediaItemIndex
        _position.postValue(player.currentPosition)
        _duration.postValue(player.duration.coerceAtLeast(0))
        if (_song.value?.id != song.id) {
            _song.postValue(song)
            fetchLyrics(song)
        }
    }

    // ── 播放控制 ──
    fun playPause() { if (player.isPlaying) player.pause() else player.play() }
    fun seekTo(ms: Long) { player.seekTo(ms); _position.value = ms }
    fun playPrev() { if (player.mediaItemCount > 0) player.seekToPreviousMediaItem() }
    fun playNext() { if (player.mediaItemCount > 0) player.seekToNextMediaItem() }
    fun playIndex(index: Int) {
        if (index in 0 until player.mediaItemCount) { player.seekTo(index, 0L); player.play() }
    }

    private fun currentMode(): PlayMode = when {
        player.shuffleModeEnabled -> PlayMode.SHUFFLE
        player.repeatMode == Player.REPEAT_MODE_ONE -> PlayMode.REPEAT_ONE
        player.repeatMode == Player.REPEAT_MODE_ALL -> PlayMode.REPEAT_ALL
        else -> PlayMode.SEQUENTIAL
    }

    /** 列表循環 → 單曲循環 → 隨機 → 順序 → 列表循環 */
    fun cyclePlayMode(): PlayMode {
        when (currentMode()) {
            PlayMode.REPEAT_ALL -> player.repeatMode = Player.REPEAT_MODE_ONE
            PlayMode.REPEAT_ONE -> { player.shuffleModeEnabled = true; player.repeatMode = Player.REPEAT_MODE_ALL }
            PlayMode.SHUFFLE -> { player.shuffleModeEnabled = false; player.repeatMode = Player.REPEAT_MODE_OFF }
            PlayMode.SEQUENTIAL -> player.repeatMode = Player.REPEAT_MODE_ALL
        }
        val m = currentMode()
        _playMode.value = m
        return m
    }

    // ── 歌詞 ──
    private fun fetchLyrics(song: Song) {
        lyricsJob?.cancel()
        _lyrics.postValue(emptyList())
        _lyricsStatus.postValue(LyricsStatus.Loading)
        lyricsJob = viewModelScope.launch {
            when (val r = lyricsRepo.getLyrics(song)) {
                is LyricsRepository.LyricsState.Success -> {
                    _lyrics.postValue(r.lines); _lyricsStatus.postValue(LyricsStatus.Found)
                }
                is LyricsRepository.LyricsState.NotFound -> _lyricsStatus.postValue(LyricsStatus.NotFound)
                is LyricsRepository.LyricsState.NoNetwork -> _lyricsStatus.postValue(LyricsStatus.NoNetwork)
                is LyricsRepository.LyricsState.Error -> _lyricsStatus.postValue(LyricsStatus.Error)
                else -> {}
            }
        }
    }

    /** 搜尋對話框選定歌詞：保存到歌詞資料夾並立即顯示 */
    fun applyDownloadedLyrics(lrcText: String) {
        val s = _song.value ?: return
        val lines = lyricsRepo.parseText(lrcText)
        if (lines.isEmpty()) return
        lyricsRepo.saveLyrics(s, lrcText)
        _lyrics.value = lines
        _lyricsStatus.value = LyricsStatus.Found
    }

    fun isNetworkAvailable(): Boolean {
        val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager?
        return try { cm?.activeNetwork != null } catch (_: Exception) { false }
    }

    private fun startProgressLoop() {
        stopProgressLoop()
        progressJob = viewModelScope.launch {
            while (isActive) {
                _position.postValue(player.currentPosition)
                val d = player.duration
                if (d > 0) _duration.postValue(d)
                delay(200L)
            }
        }
    }
    private fun stopProgressLoop() { progressJob?.cancel(); progressJob = null }

    override fun onCleared() {
        player.removeListener(listener)   // 不釋放播放器
        PlayerHolder.saveState(app)
        stopProgressLoop(); lyricsJob?.cancel()
        super.onCleared()
    }
}
