package com.carmusic.player.ui.library

import android.Manifest
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.graphics.Typeface
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import com.carmusic.player.PlayerHolder
import com.carmusic.player.PlaylistHolder
import com.carmusic.player.R
import com.carmusic.player.data.repository.MusicLibrary
import com.carmusic.player.data.model.Song
import com.carmusic.player.databinding.ActivityLibraryBinding
import com.carmusic.player.ui.player.PlayerActivity
import com.carmusic.player.util.FolderUtil
import com.carmusic.player.util.StoragePermission
import kotlinx.coroutines.launch

class LibraryActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_SKIP_RESUME  = "skip_resume"
        const val EXTRA_FORCE_RESUME = "force_resume"
        private const val KEY_FOLDER = "open_folder"
    }

    private lateinit var b: ActivityLibraryBinding
    private val vm: LibraryViewModel by viewModels()
    private lateinit var songAdapter: SongAdapter
    private lateinit var folderAdapter: FolderAdapter
    private lateinit var gridManager: GridLayoutManager
    private lateinit var listManager: LinearLayoutManager

    private var openFolderKey: String? = null     // 目前開啟的資料夾（null = 資料夾總覽）
    private var currentList: List<Song> = emptyList()   // 畫面上歌曲清單 = 播放佇列
    private var hasResumed = false
    private var freshLaunch = false
    private var waitingAllFiles = false      // 已前往設定頁授予「所有檔案存取」，回來後要重新整理

    private val permLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) { vm.start(); requestNotificationPermission(); maybePromptAllFiles() }
        else Toast.makeText(this, "需要讀取音樂檔案的權限", Toast.LENGTH_LONG).show()
    }

    // Android 13+：背景播放的通知需要通知權限
    private val notifLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        freshLaunch = savedInstanceState == null
        openFolderKey = savedInstanceState?.getString(KEY_FOLDER)
        b = ActivityLibraryBinding.inflate(layoutInflater)
        setContentView(b.root)

        setupLists()
        setupSearch()
        setupBack()
        observeViewModel()
        checkPermission()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(KEY_FOLDER, openFolderKey)
    }

    // 從播放畫面按「主頁面」回來：回到資料夾總覽
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra(EXTRA_SKIP_RESUME, false)) {
            openFolderKey = null
            if (b.etSearch.text.isNotEmpty()) b.etSearch.setText("") else render()
        }
    }

    override fun onStart() {
        super.onStart()
        vm.reloadIfStale()          // 回到 App 時偵測檔案系統的變動
    }

    override fun onResume() {
        super.onResume()
        updateHighlight()
        if (waitingAllFiles && StoragePermission.hasAllFilesAccess()) {
            waitingAllFiles = false
            vm.refresh()
        }
    }

    // ── 清單 ──
    private fun setupLists() {
        gridManager = GridLayoutManager(this, 2)     // 兩排資料夾
        listManager = LinearLayoutManager(this)
        songAdapter = SongAdapter { song -> playFromList(song) }
        folderAdapter = FolderAdapter { folder ->
            openFolderKey = folder.key
            render()
            b.recyclerView.scrollToPosition(0)
        }
        b.recyclerView.itemAnimator = null
    }

    /** 播放：佇列就是畫面上的清單（資料夾內依檔名順序；搜尋時依搜尋結果順序） */
    private fun playFromList(song: Song) {
        val list = currentList
        val idx = list.indexOfFirst { it.id == song.id }
        if (idx < 0) return
        PlayerActivity.start(this, list, idx)
    }

    private fun setupSearch() {
        b.etSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
            override fun afterTextChanged(s: Editable?) {}
            override fun onTextChanged(s: CharSequence?, st: Int, bf: Int, c: Int) {
                val q = s?.toString() ?: ""
                vm.search(q)
                if (q.isBlank()) render()   // 有關鍵字時，等搜尋結果更新再顯示
            }
        })
        b.etSearch.setOnEditorActionListener { v, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                imm.hideSoftInputFromWindow(v.windowToken, 0)
                true
            } else false
        }
    }

    // ── 返回：搜尋 → 清除；資料夾 → 回總覽；總覽 → 離開 ──
    private fun setupBack() {
        b.btnBack.setOnClickListener { handleBack() }
        b.btnRefresh.setOnClickListener { vm.refresh() }
        b.btnDiag.setOnClickListener { showDiagnostics() }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (!handleBack()) {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })
    }

    /** 回傳 true 表示已在畫面內處理 */
    private fun handleBack(): Boolean {
        return when {
            b.etSearch.text.isNotBlank() -> { b.etSearch.setText(""); true }
            openFolderKey != null -> { openFolderKey = null; render(); true }
            else -> false
        }
    }

    // ── 畫面切換 ──
    private fun render() {
        val query = b.etSearch.text.toString().trim()
        val folders = vm.folders.value ?: emptyList()
        val folder = openFolderKey?.let { k -> folders.firstOrNull { it.key == k } }
        if (openFolderKey != null && folder == null && vm.hasLoaded) openFolderKey = null

        when {
            query.isNotEmpty() -> {
                val results = vm.songs.value ?: emptyList()
                showSongList(results, "搜尋結果", showBack = true, emptyText = "沒有符合「$query」的歌曲")
            }
            folder != null -> showSongList(folder.songs, folder.name, showBack = true, emptyText = "這個資料夾沒有歌曲")
            else -> showFolders(folders)
        }
    }

    private fun showFolders(folders: List<FolderUtil.FolderItem>) {
        currentList = emptyList()
        b.btnBack.visibility = View.GONE
        b.tvTitle.text = getString(com.carmusic.player.R.string.app_name)
        b.tvSongCount.text = "${folders.size} 個資料夾・${vm.all.size} 首"
        if (b.recyclerView.layoutManager !== gridManager) b.recyclerView.layoutManager = gridManager
        if (b.recyclerView.adapter !== folderAdapter) b.recyclerView.adapter = folderAdapter
        folderAdapter.submit(folders)
        setEmpty(folders.isEmpty() && vm.hasLoaded, "找不到音樂檔案\n請確認裝置有音樂或已授予讀取權限")
    }

    private fun showSongList(list: List<Song>, title: String, showBack: Boolean, emptyText: String) {
        currentList = list
        b.btnBack.visibility = if (showBack) View.VISIBLE else View.GONE
        b.tvTitle.text = title
        b.tvSongCount.text = "${list.size} 首"
        if (b.recyclerView.layoutManager !== listManager) b.recyclerView.layoutManager = listManager
        if (b.recyclerView.adapter !== songAdapter) b.recyclerView.adapter = songAdapter
        songAdapter.submitList(list)
        setEmpty(list.isEmpty(), emptyText)
        updateHighlight()
    }

    private fun setEmpty(empty: Boolean, text: String) {
        b.tvEmpty.text = text
        b.tvEmpty.visibility = if (empty) View.VISIBLE else View.GONE
    }

    private fun updateHighlight() {
        if (!::songAdapter.isInitialized) return
        val id = PlayerHolder.get(this).currentMediaItem?.mediaId?.toLongOrNull() ?: -1L
        songAdapter.setHighlight(id)
    }

    private fun observeViewModel() {
        vm.folders.observe(this) { folders ->
            val q = b.etSearch.text.toString()
            if (q.isNotBlank()) vm.search(q) else render()   // 搜尋中：重新搜尋，結果更新後自動顯示
            if (folders.isNotEmpty()) resumeLastSessionIfNeeded(vm.all)
        }
        vm.songs.observe(this) {
            if (b.etSearch.text.isNotBlank()) render()
        }
        vm.loading.observe(this) { loading ->
            b.progressBar.visibility = if (loading) View.VISIBLE else View.GONE
            b.btnRefresh.isEnabled = !loading
            b.btnRefresh.alpha = if (loading) 0.4f else 1f
        }
        vm.message.observe(this) { msg ->
            msg ?: return@observe
            Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
            vm.clearMessage()
        }
    }

    /**
     * 重新開啟 App 時回到播放畫面：
     *  - 背景仍在播放 → 直接回到播放畫面，接上目前歌曲與進度
     *  - 行程已被關閉 → 依上次的歌曲與位置，以「該資料夾的檔名順序」重建佇列接續
     */
    private fun resumeLastSessionIfNeeded(all: List<Song>) {
        if (hasResumed) return
        hasResumed = true

        val skip  = intent.getBooleanExtra(EXTRA_SKIP_RESUME, false)
        val force = intent.getBooleanExtra(EXTRA_FORCE_RESUME, false)
        if (skip || !(freshLaunch || force)) return

        if (PlayerHolder.hasQueue(this) && PlaylistHolder.songs.isNotEmpty()) {
            PlaylistHolder.songs.getOrNull(PlaylistHolder.currentIndex)?.let {
                openFolderKey = FolderUtil.folderKey(it)
            }
            render()
            PlayerActivity.resume(this)
            return
        }

        val last = PlayerHolder.loadLastState(this) ?: return
        val song = all.firstOrNull { it.id == last.songId } ?: return
        val key = FolderUtil.folderKey(song)
        val folderSongs = FolderUtil.songsInFolder(all, key)
        val idx = folderSongs.indexOfFirst { it.id == song.id }
        if (idx < 0) return

        openFolderKey = key
        render()
        PlayerHolder.setQueue(this, folderSongs, idx, last.positionMs, play = last.wasPlaying)
        PlayerActivity.resume(this)
    }

    /** Android 11+：沒有「所有檔案存取」就讀不到媒體庫沒收錄的音樂，第一次詢問一次 */
    private fun maybePromptAllFiles() {
        if (!StoragePermission.needsPrompt()) return
        val prefs = getSharedPreferences("car_music_prefs", Context.MODE_PRIVATE)
        if (prefs.getBoolean("asked_all_files", false)) return
        prefs.edit().putBoolean("asked_all_files", true).apply()
        AlertDialog.Builder(this)
            .setTitle("需要「所有檔案存取」")
            .setMessage("部分音樂（例如未被系統收錄的 FLAC、USB 或 SD 卡上的檔案）需要這個權限才讀得到。\n\n請在下一個畫面開啟 CarMusic 的開關，再按返回。")
            .setPositiveButton("前往設定") { _, _ ->
                waitingAllFiles = true
                StoragePermission.openSettings(this)
            }
            .setNegativeButton("稍後", null)
            .show()
    }

    /** 診斷資訊：列出權限、媒體庫筆數、各儲存空間掃描結果與資料夾，方便找出為什麼有些歌沒出現 */
    private fun showDiagnostics() {
        Toast.makeText(this, "診斷中，請稍候…", Toast.LENGTH_SHORT).show()
        lifecycleScope.launch {
            val report = MusicLibrary.diagnose(applicationContext)
            val tv = TextView(this@LibraryActivity).apply {
                this.text = report
                textSize = 15f
                typeface = Typeface.MONOSPACE
                setTextIsSelectable(true)
                setTextColor(ContextCompat.getColor(context, R.color.text_primary))
                setPadding(32, 24, 32, 24)
            }
            val sv = ScrollView(this@LibraryActivity).apply {
                setBackgroundColor(ContextCompat.getColor(context, R.color.bg_surface))
                addView(tv)
            }
            val builder = AlertDialog.Builder(this@LibraryActivity)
                .setTitle("診斷資訊")
                .setView(sv)
                .setPositiveButton("複製") { _, _ ->
                    val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("diagnostics", report))
                    Toast.makeText(this@LibraryActivity, "已複製", Toast.LENGTH_SHORT).show()
                }
                .setNegativeButton("關閉", null)
            if (StoragePermission.needsPrompt()) {
                builder.setNeutralButton("授予所有檔案存取") { _, _ ->
                    waitingAllFiles = true
                    StoragePermission.openSettings(this@LibraryActivity)
                }
            }
            builder.show()
        }
    }

    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun checkPermission() {
        val perm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
            Manifest.permission.READ_MEDIA_AUDIO
        else
            Manifest.permission.READ_EXTERNAL_STORAGE

        if (ContextCompat.checkSelfPermission(this, perm) == PackageManager.PERMISSION_GRANTED) {
            vm.start()
            requestNotificationPermission()
            maybePromptAllFiles()
        } else {
            permLauncher.launch(perm)
        }
    }
}
