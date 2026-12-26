package com.carmusic.player.data.repository

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import com.carmusic.player.PlayerHolder
import com.carmusic.player.data.model.Song
import com.carmusic.player.util.FolderUtil
import com.carmusic.player.util.StoragePermission
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 全 App 共用的曲庫，資料來源有兩個：
 *  1. Android 媒體資料庫（MediaStore）
 *  2. 直接掃描檔案系統（補上媒體庫漏掉的 FLAC、USB / SD 卡上的音樂）
 * 兩邊合併後依資料夾分組；每次更新都會同步播放佇列。
 */
object MusicLibrary {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val handler = Handler(Looper.getMainLooper())

    private val _folders = MutableLiveData<List<FolderUtil.FolderItem>>(emptyList())
    val folders: LiveData<List<FolderUtil.FolderItem>> = _folders

    private val _loading = MutableLiveData(false)
    val loading: LiveData<Boolean> = _loading

    private val _message = MutableLiveData<String?>()
    val message: LiveData<String?> = _message

    @Volatile
    var all: List<Song> = emptyList()
        private set

    var hasLoaded = false
        private set

    @Volatile private var lastScan: FileScanner.Result? = null
    @Volatile private var lastDropped = 0
    @Volatile private var lastStoreCount = 0
    private var lastLoadAt = 0L

    private var appContext: Context? = null
    private var observer: ContentObserver? = null
    private var job: Job? = null
    private var enrichJob: Job? = null

    private val autoReload = Runnable { appContext?.let { reload(it, silent = true) } }

    fun clearMessage() { _message.value = null }

    /** 取得讀取權限後呼叫：開始監看並載入曲庫（可重複呼叫） */
    fun start(context: Context) {
        val app = context.applicationContext
        appContext = app
        if (observer == null) {
            val obs = object : ContentObserver(handler) {
                override fun onChange(selfChange: Boolean) {
                    handler.removeCallbacks(autoReload)
                    handler.postDelayed(autoReload, 1500L)
                }
            }
            app.contentResolver.registerContentObserver(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, true, obs
            )
            observer = obs
        }
        reload(app)
    }

    /** 回到 App 時，如果距離上次更新超過 20 秒就悄悄重新載入（偵測檔案系統的變動） */
    fun reloadIfStale(context: Context) {
        if (!hasLoaded || job?.isActive == true) return
        if (SystemClock.elapsedRealtime() - lastLoadAt > 20_000L) reload(context, silent = true)
    }

    fun reload(context: Context, silent: Boolean = false) = load(context, silent, report = false)

    /** 重新整理按鈕 */
    fun refresh(context: Context) = load(context, silent = false, report = true)

    private fun load(context: Context, silent: Boolean, report: Boolean) {
        val app = context.applicationContext
        appContext = app
        job?.cancel()
        enrichJob?.cancel()
        job = scope.launch {
            if (!silent) _loading.value = true
            try {
                // 1. 媒體庫（很快）
                val store = withContext(Dispatchers.IO) { dropDeleted(MusicRepository(app).getAllSongs()) }
                lastStoreCount = store.size
                if (!hasLoaded) apply(app, store)          // 先讓畫面有東西

                // 2. 檔案系統掃描，補上媒體庫沒有的檔案
                val scan = withContext(Dispatchers.IO) { FileScanner.scan(app) }
                lastScan = scan
                val extra = withContext(Dispatchers.IO) { FileScanner.extraSongs(store, scan.files) }
                val merged = store + extra
                apply(app, merged)
                lastLoadAt = SystemClock.elapsedRealtime()

                if (report) {
                    val folderCount = _folders.value?.size ?: 0
                    _message.value = "已更新：共 ${merged.size} 首、$folderCount 個資料夾" +
                        "（媒體庫 ${store.size}、檔案掃描補上 ${extra.size}）" +
                        if (scan.timedOut) "\n掃描時間過長已中止，部分檔案可能未列出" else ""
                }

                // 3. 背景補上歌手 / 專輯 / 時長 / 封面
                startEnrich(app, merged)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _message.value = "無法讀取音樂：${e.message}"
            } finally {
                if (isActive) _loading.value = false
            }
        }
    }

    private fun startEnrich(app: Context, base: List<Song>) {
        enrichJob?.cancel()
        enrichJob = scope.launch {
            try {
                val enriched = withContext(Dispatchers.IO) { MetaEnricher.enrich(app, base) }
                if (enriched != null) apply(app, enriched)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) { }
        }
    }

    private fun apply(app: Context, songs: List<Song>) {
        all = songs
        hasLoaded = true
        _folders.value = FolderUtil.buildFolders(songs)
        PlayerHolder.syncQueue(app, songs)
    }

    /**
     * 媒體庫可能還留著已被刪除／移走的檔案。只有在「資料夾讀得到、但檔案確實不在」時才排除；
     * 若超過一半被判定不存在，多半是權限或掛載路徑問題，就完全不過濾。
     */
    private fun dropDeleted(list: List<Song>): List<Song> {
        lastDropped = 0
        val deleted = HashSet<Long>()
        val listable = HashMap<String, Boolean>()
        for (s in list) {
            if (s.path.isBlank()) continue
            val f = File(s.path)
            val dir = f.parent ?: continue
            val ok = listable.getOrPut(dir) {
                try { File(dir).let { it.canRead() && it.list() != null } } catch (_: Exception) { false }
            }
            if (ok && !f.exists()) deleted.add(s.id)
        }
        if (deleted.isEmpty() || deleted.size > list.size / 2) return list
        lastDropped = deleted.size
        return list.filter { it.id !in deleted }
    }

    // ───────────────────────── 診斷資訊 ─────────────────────────

    suspend fun diagnose(app: Context): String = withContext(Dispatchers.IO) {
        val sb = StringBuilder()
        val ver = try { app.packageManager.getPackageInfo(app.packageName, 0).versionName } catch (_: Exception) { "?" }
        sb.appendLine("App 版本：$ver")
        sb.appendLine("裝置：${Build.MANUFACTURER} ${Build.MODEL}")
        sb.appendLine("Android ${Build.VERSION.RELEASE}（API ${Build.VERSION.SDK_INT}）")

        val perm = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO
                   else Manifest.permission.READ_EXTERNAL_STORAGE
        val granted = ContextCompat.checkSelfPermission(app, perm) == PackageManager.PERMISSION_GRANTED
        sb.appendLine("音訊讀取權限：${if (granted) "已授予" else "未授予"}")
        sb.appendLine(
            if (Build.VERSION.SDK_INT >= 30)
                "所有檔案存取：${if (StoragePermission.hasAllFilesAccess()) "已授予" else "未授予（可能讀不到媒體庫沒收錄的檔案）"}"
            else "所有檔案存取：此版本不需要"
        )

        // 媒體庫原始資料
        var total = 0; var music = 0; var noDur = 0
        try {
            app.contentResolver.query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                arrayOf(MediaStore.Audio.Media.IS_MUSIC, MediaStore.Audio.Media.DURATION),
                null, null, null
            )?.use { c ->
                while (c.moveToNext()) {
                    total++
                    if (c.getInt(0) != 0) music++
                    if (c.getLong(1) <= 10_000L) noDur++
                }
            }
        } catch (e: Exception) {
            sb.appendLine("媒體庫查詢失敗：${e.message}")
        }
        sb.appendLine()
        sb.appendLine("【媒體庫】共 $total 筆音訊")
        sb.appendLine("  標成音樂：$music　時長為 0 或 10 秒以下：$noDur")
        sb.appendLine("  （舊版會漏掉時長為 0 的檔案，這版已改善）")
        sb.appendLine("  納入曲庫：$lastStoreCount 首　已移除(檔案不存在)：$lastDropped 首")

        // 檔案系統掃描
        val scan = lastScan ?: FileScanner.scan(app).also { lastScan = it }
        sb.appendLine()
        sb.appendLine("【檔案系統掃描】")
        if (scan.roots.isEmpty()) sb.appendLine("  找不到任何儲存空間")
        for (r in scan.roots) {
            sb.appendLine("  ${r.path}")
            sb.appendLine("    ${if (r.listable) "可讀取" else "無法讀取（沒有權限或未掛載）"}，音訊檔 ${r.audioCount} 個")
        }
        if (scan.timedOut) sb.appendLine("  ⚠ 掃描超過時間上限，已中止")

        // 曲庫內容
        val songs = all
        val fileOnly = songs.count { it.isFileOnly }
        sb.appendLine()
        sb.appendLine("【目前曲庫】共 ${songs.size} 首（媒體庫 ${songs.size - fileOnly}、檔案掃描補上 $fileOnly）")
        val groups = songs.groupBy { FolderUtil.folderKey(it) }
        sb.appendLine("資料夾 ${groups.size} 個：")
        var lines = 0
        for (key in groups.keys.sortedWith(Comparator { a, b -> FolderUtil.compareName(a, b) })) {
            if (lines++ >= 80) { sb.appendLine("  …（其餘省略）"); break }
            val list = groups.getValue(key)
            val fo = list.count { it.isFileOnly }
            sb.appendLine("  $key")
            sb.appendLine("    ${list.size} 首" + if (fo > 0) "（其中 $fo 首由檔案掃描補上）" else "")
        }
        sb.toString()
    }
}
