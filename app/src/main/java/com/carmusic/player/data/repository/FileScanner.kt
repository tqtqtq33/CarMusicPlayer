package com.carmusic.player.data.repository

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.SystemClock
import android.os.storage.StorageManager
import com.carmusic.player.data.model.Song
import java.io.File

/**
 * 直接走訪儲存空間找音樂檔（內部儲存、SD 卡、USB 隨身碟）。
 * 車機的系統媒體掃描器常常漏掉 FLAC 或外接儲存裝置，原廠播放器則是自己掃描檔案，
 * 所以這裡補上「媒體庫沒有、但檔案實際存在」的歌曲。
 */
object FileScanner {

    val AUDIO_EXT = setOf("mp3", "flac", "wav", "m4a", "aac", "ogg", "oga", "opus")

    private val SKIP_DIRS = setOf("android", "ringtones", "notifications", "alarms", "lost.dir", "cache", "thumbnails")
    private const val MIN_SIZE = 100 * 1024L
    private const val MAX_DEPTH = 10
    private const val TIME_LIMIT_MS = 25_000L

    data class RootInfo(val path: String, val listable: Boolean, val audioCount: Int)
    data class Result(val files: List<File>, val roots: List<RootInfo>, val timedOut: Boolean)

    /** 所有可能存放音樂的儲存空間根目錄（以真實路徑去除重複） */
    fun roots(context: Context): List<File> {
        val map = LinkedHashMap<String, File>()
        fun add(f: File?) {
            if (f == null) return
            try {
                if (f.exists()) map.putIfAbsent(f.canonicalPath, f)
            } catch (_: Exception) { }
        }

        add(Environment.getExternalStorageDirectory())

        context.getExternalFilesDirs(null).forEach { f ->
            val p = f?.absolutePath ?: return@forEach
            val i = p.indexOf("/Android/")
            if (i > 0) add(File(p.substring(0, i)))
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                context.getSystemService(StorageManager::class.java)
                    ?.storageVolumes?.forEach { add(it.directory) }
            } catch (_: Exception) { }
        }

        // SD 卡 / USB：/storage/<磁碟代號>
        File("/storage").listFiles()?.forEach { d ->
            if (d.isDirectory && d.name != "self" && d.name != "emulated") add(d)
        }
        // 部分車機把 USB 掛在 /mnt 底下
        File("/mnt").listFiles()?.forEach { d ->
            val n = d.name.lowercase()
            if (d.isDirectory && (n.startsWith("usb") || n.startsWith("udisk") ||
                        n.startsWith("ext") || n.startsWith("sd"))) add(d)
        }
        return map.values.toList()
    }

    private fun shouldEnter(d: File): Boolean {
        val n = d.name.lowercase()
        return !n.startsWith(".") && n !in SKIP_DIRS
    }

    fun scan(context: Context): Result {
        val start = SystemClock.elapsedRealtime()
        val out = ArrayList<File>()
        val infos = ArrayList<RootInfo>()
        val seen = HashSet<String>()
        var timedOut = false

        for (root in roots(context)) {
            val listable = try { root.canRead() && root.list() != null } catch (_: Exception) { false }
            var count = 0
            if (listable && !timedOut) {
                try {
                    val walk = root.walkTopDown()
                        .maxDepth(MAX_DEPTH)
                        .onEnter { d -> d == root || shouldEnter(d) }
                        .onFail { _, _ -> }
                    for (f in walk) {
                        if (SystemClock.elapsedRealtime() - start > TIME_LIMIT_MS) { timedOut = true; break }
                        if (f.isFile && f.extension.lowercase() in AUDIO_EXT && f.length() >= MIN_SIZE) {
                            if (seen.add(f.absolutePath)) { out.add(f); count++ }
                        }
                    }
                } catch (_: Exception) { }
            }
            infos.add(RootInfo(root.absolutePath, listable, count))
        }
        return Result(out, infos, timedOut)
    }

    /** 同一個檔案可能以不同路徑出現（/storage/XXXX 與 /mnt/media_rw/XXXX）：用「資料夾名/檔名|大小」判斷 */
    private fun signature(path: String, size: Long): String {
        val f = File(path)
        return (f.parentFile?.name ?: "").lowercase() + "/" + f.name.lowercase() + "|" + size
    }

    /** 檔案系統找得到、但媒體庫沒有的歌曲 */
    fun extraSongs(store: List<Song>, files: List<File>): List<Song> {
        val paths = HashSet<String>()
        val sigs = HashSet<String>()
        store.forEach { paths.add(it.path); sigs.add(signature(it.path, it.fileSizeBytes)) }

        val covers = HashMap<String, String>()
        val out = ArrayList<Song>()
        for (f in files) {
            val p = f.absolutePath
            if (p in paths) continue
            val size = f.length()
            if (!sigs.add(signature(p, size))) continue
            out.add(buildSong(f, size, covers))
        }
        return out
    }

    private fun buildSong(f: File, size: Long, covers: HashMap<String, String>): Song {
        val dir = f.parentFile
        val cover = if (dir == null) "" else covers.getOrPut(dir.absolutePath) { findCover(dir) }
        return Song(
            id = stableId(f.absolutePath),
            title = f.nameWithoutExtension,
            artist = "未知藝術家",
            album = dir?.name ?: "未知專輯",
            albumId = 0L,
            path = f.absolutePath,
            uriString = Uri.fromFile(f).toString(),
            durationMs = 0L,
            fileSizeBytes = size,
            mimeType = mimeOf(f.extension.lowercase()),
            folder = dir?.name ?: "",
            artPath = cover
        )
    }

    /** 由路徑算出固定的負數 ID（≤ -2），與媒體庫的正數 ID 不會衝突 */
    private fun stableId(path: String): Long {
        var h = 1125899906842597L
        for (c in path) h = 31L * h + c.code
        return -(h and Long.MAX_VALUE) - 2L
    }

    private fun findCover(dir: File): String {
        val names = setOf("cover", "folder", "front", "album", "albumart", "albumartsmall")
        val exts = setOf("jpg", "jpeg", "png")
        return try {
            dir.listFiles()?.firstOrNull {
                it.isFile && it.nameWithoutExtension.lowercase() in names && it.extension.lowercase() in exts
            }?.absolutePath ?: ""
        } catch (_: Exception) { "" }
    }

    private fun mimeOf(ext: String) = when (ext) {
        "mp3" -> "audio/mpeg"
        "flac" -> "audio/flac"
        "wav" -> "audio/x-wav"
        "m4a" -> "audio/mp4"
        "aac" -> "audio/aac"
        "ogg", "oga" -> "audio/ogg"
        "opus" -> "audio/opus"
        else -> "audio/*"
    }
}
