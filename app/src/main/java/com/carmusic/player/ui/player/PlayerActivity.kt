package com.carmusic.player.ui.player

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.widget.Toast
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.carmusic.player.PlayerHolder
import com.carmusic.player.PlaylistHolder
import com.carmusic.player.R
import com.carmusic.player.data.model.Song
import com.carmusic.player.databinding.ActivityPlayerBinding
import com.carmusic.player.ui.library.LibraryActivity

class PlayerActivity : AppCompatActivity() {

    companion object {
        /** 從曲庫點歌：建立播放佇列（若點的就是正在播的同一首則不重播） */
        fun start(context: Context, songs: List<Song>, index: Int) {
            val p = PlayerHolder.get(context)
            val same = p.mediaItemCount == songs.size &&
                p.currentMediaItem?.mediaId == songs.getOrNull(index)?.id?.toString()
            if (same) PlaylistHolder.songs = songs
            else PlayerHolder.setQueue(context, songs, index)
            context.startActivity(Intent(context, PlayerActivity::class.java))
        }

        /** 回到正在（或上次）播放的畫面，不改動目前播放狀態 */
        fun resume(context: Context) {
            context.startActivity(Intent(context, PlayerActivity::class.java))
        }
    }

    private lateinit var binding: ActivityPlayerBinding
    private val vm: PlayerViewModel by viewModels()
    private var isSeeking = false
    private var currentFolder: String? = null   // null = 顯示資料夾清單
    private lateinit var browseAdapter: BrowseAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // 行程被系統回收後畫面被還原、但播放佇列已不在：交給曲庫頁依上次記錄重建
        if (!PlayerHolder.hasQueue(this) || PlaylistHolder.songs.isEmpty()) {
            startActivity(Intent(this, LibraryActivity::class.java).putExtra(LibraryActivity.EXTRA_FORCE_RESUME, true))
            finish()
            return
        }

        binding = ActivityPlayerBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setupControls()
        setupBrowser()
        observeViewModel()
        vm.syncSong()
    }

    override fun onStart() {
        super.onStart()
        if (::binding.isInitialized) {
            // 確保背景播放服務在執行（Activity 在前景時啟動不受限制）
            startService(Intent(this, MusicService::class.java))
            vm.syncSong()
        }
    }

    override fun onStop() {
        super.onStop()
        PlayerHolder.saveState(this)
    }

    // ── 控制 ──
    private fun setupControls() {
        binding.btnPlayPause.setOnClickListener {
            startService(Intent(this, MusicService::class.java))
            vm.playPause()
        }
        binding.btnPrev.setOnClickListener { vm.playPrev() }
        binding.btnNext.setOnClickListener { vm.playNext() }
        binding.btnPlayMode.setOnClickListener {
            Toast.makeText(this, vm.cyclePlayMode().label, Toast.LENGTH_SHORT).show()
        }
        binding.btnSearchLyrics.setOnClickListener {
            if (!vm.isNetworkAvailable()) {
                Toast.makeText(this, "目前離線，無法搜尋歌詞", Toast.LENGTH_SHORT).show()
            } else {
                vm.song.value?.let { song ->
                    LyricsSearchDialog(this, song, lifecycleScope) { lrc -> vm.applyDownloadedLyrics(lrc) }.show()
                }
            }
        }

        // 右側：上一頁（歌曲清單→資料夾清單→離開）、主頁面
        binding.btnBack.setOnClickListener { goBack() }
        binding.btnHome.setOnClickListener {
            startActivity(
                Intent(this, LibraryActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    .putExtra(LibraryActivity.EXTRA_SKIP_RESUME, true)
            )
            finish()
        }

        binding.seekBar.setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: android.widget.SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser) binding.tvCurrentTime.text = formatMs(progress.toLong())
            }
            override fun onStartTrackingTouch(sb: android.widget.SeekBar) { isSeeking = true }
            override fun onStopTrackingTouch(sb: android.widget.SeekBar) {
                isSeeking = false
                vm.seekTo(sb.progress.toLong())
            }
        })
    }

    private fun goBack() {
        if (currentFolder != null) showFolders() else finish()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() = goBack()

    // ── 右側資料夾 / 歌曲清單 ──
    private fun setupBrowser() {
        browseAdapter = BrowseAdapter(
            onFolder = { showSongs(it) },
            onSong = { index -> vm.playIndex(index) }
        )
        binding.browseList.layoutManager = LinearLayoutManager(this)
        binding.browseList.adapter = browseAdapter
        binding.browseList.itemAnimator = null

        // 一開始顯示目前播放歌曲所在的資料夾
        val cur = PlaylistHolder.songs.getOrNull(PlaylistHolder.currentIndex)
        if (cur != null) showSongs(folderKey(cur)) else showFolders()
    }

    private fun folderKey(s: Song) = s.folder.ifBlank { "其他" }

    private fun showFolders() {
        currentFolder = null
        binding.tvPanelTitle.text = "音樂資料夾"
        val groups = PlaylistHolder.songs.groupBy { folderKey(it) }
        browseAdapter.submit(groups.map { (name, list) ->
            BrowseAdapter.Item(name = name, sub = "${list.size} 首", isFolder = true, folderKey = name)
        })
        browseAdapter.setPlayingIndex(-1)
    }

    private fun showSongs(folder: String) {
        currentFolder = folder
        binding.tvPanelTitle.text = folder
        val items = PlaylistHolder.songs.mapIndexedNotNull { idx, s ->
            if (folderKey(s) == folder)
                BrowseAdapter.Item(name = s.title, sub = s.artist, isFolder = false, songIndex = idx)
            else null
        }
        browseAdapter.submit(items)
        browseAdapter.setPlayingIndex(PlaylistHolder.currentIndex)
        val pos = browseAdapter.positionOfSong(PlaylistHolder.currentIndex)
        if (pos >= 0) binding.browseList.scrollToPosition(pos)
    }

    // ── 方向盤 / 實體按鍵 ──
    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean = when (keyCode) {
        KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_DPAD_RIGHT -> { vm.playNext(); true }
        KeyEvent.KEYCODE_MEDIA_PREVIOUS, KeyEvent.KEYCODE_DPAD_LEFT -> { vm.playPrev(); true }
        KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_DPAD_CENTER -> { vm.playPause(); true }
        else -> super.onKeyDown(keyCode, event)
    }

    // ── 觀察 ViewModel ──
    private fun observeViewModel() {
        vm.song.observe(this) { song ->
            song ?: return@observe
            binding.tvTitle.text = song.title
            binding.tvArtist.text = song.artist
            browseAdapter.setPlayingIndex(if (currentFolder == null) -1 else PlaylistHolder.currentIndex)
            if (currentFolder != null) {
                val pos = browseAdapter.positionOfSong(PlaylistHolder.currentIndex)
                if (pos >= 0) binding.browseList.scrollToPosition(pos)
            }
        }

        vm.isPlaying.observe(this) { playing ->
            binding.btnPlayPause.setImageResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play)
        }

        vm.position.observe(this) { ms ->
            if (!isSeeking) {
                binding.seekBar.progress = ms.toInt()
                binding.tvCurrentTime.text = formatMs(ms)
            }
            binding.lyricsView.updatePosition(ms)
        }

        vm.duration.observe(this) { dur ->
            binding.seekBar.max = dur.toInt()
            binding.tvDuration.text = formatMs(dur)
        }

        vm.lyrics.observe(this) { lines -> binding.lyricsView.setLyrics(lines) }

        vm.playMode.observe(this) { mode ->
            binding.btnPlayMode.setImageResource(
                when (mode) {
                    PlayerViewModel.PlayMode.SEQUENTIAL -> R.drawable.ic_list
                    PlayerViewModel.PlayMode.REPEAT_ALL -> R.drawable.ic_repeat
                    PlayerViewModel.PlayMode.REPEAT_ONE -> R.drawable.ic_repeat_one
                    PlayerViewModel.PlayMode.SHUFFLE -> R.drawable.ic_shuffle
                }
            )
            binding.tvPlayMode.text = mode.label
        }

        vm.lyricsStatus.observe(this) { status ->
            binding.lyricsProgress.visibility = if (status == PlayerViewModel.LyricsStatus.Loading) View.VISIBLE else View.GONE
            val hint = when (status) {
                PlayerViewModel.LyricsStatus.NotFound -> "找不到歌詞"
                PlayerViewModel.LyricsStatus.NoNetwork -> "尚未下載歌詞（目前離線）"
                PlayerViewModel.LyricsStatus.Error -> "歌詞載入失敗"
                else -> null
            }
            binding.tvLyricsHint.text = hint ?: ""
            binding.tvLyricsHint.visibility = if (hint != null) View.VISIBLE else View.GONE
        }
    }

    private fun formatMs(ms: Long): String {
        val s = (ms / 1000).coerceAtLeast(0)
        return "%d:%02d".format(s / 60, s % 60)
    }
}
