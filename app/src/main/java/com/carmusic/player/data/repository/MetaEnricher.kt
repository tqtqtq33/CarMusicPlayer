package com.carmusic.player.data.repository

import android.content.Context
import android.media.MediaMetadataRetriever
import com.carmusic.player.data.model.Song
import com.carmusic.player.util.FolderUtil
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONObject
import java.io.File

/** 檔案掃描補上的歌曲一開始只有檔名；這裡在背景讀取標籤，結果存成快取，之後不用再讀 */
object MetaEnricher {

    private val coverMisses = HashSet<String>()

    private fun cacheFile(ctx: Context) = File(ctx.filesDir, "fs_meta.json")

    private fun loadCache(ctx: Context): JSONObject =
        try { JSONObject(cacheFile(ctx).readText()) } catch (_: Exception) { JSONObject() }

    /** 回傳 null 表示沒有任何變動 */
    suspend fun enrich(ctx: Context, songs: List<Song>): List<Song>? {
        val cache = loadCache(ctx)
        var cacheDirty = false
        var changed = false
        val result = ArrayList<Song>(songs.size)

        for (s in songs) {
            currentCoroutineContext().ensureActive()
            val needsMeta = s.isFileOnly || s.durationMs <= 0
            if (!needsMeta || s.path.isBlank()) { result.add(s); continue }

            val f = File(s.path)
            val key = "${s.path}|${s.fileSizeBytes}|${f.lastModified()}"
            var m = cache.optJSONObject(key)
            if (m == null) {
                m = readMeta(s.path)
                cache.put(key, m)
                cacheDirty = true
            }
            val title = m.optString("title")
            val artist = m.optString("artist")
            val album = m.optString("album")
            val dur = m.optLong("dur", 0L)

            val updated = if (s.isFileOnly) {
                s.copy(
                    title = if (title.isNotBlank()) title else s.title,
                    artist = if (artist.isNotBlank()) artist else s.artist,
                    album = if (album.isNotBlank()) album else s.album,
                    durationMs = if (dur > 0) dur else s.durationMs
                )
            } else {
                s.copy(durationMs = if (dur > 0) dur else s.durationMs)
            }
            if (updated != s) changed = true
            result.add(updated)
        }

        if (cacheDirty) {
            try { cacheFile(ctx).writeText(cache.toString()) } catch (_: Exception) { }
        }

        // 內嵌封面：每個資料夾只取一次
        val withCovers = attachEmbeddedCovers(ctx, result)
        if (withCovers) changed = true

        return if (changed) result else null
    }

    private fun readMeta(path: String): JSONObject {
        val o = JSONObject()
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(path)
            o.put("title", r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE) ?: "")
            o.put("artist", r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
                ?: r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST) ?: "")
            o.put("album", r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM) ?: "")
            o.put("dur", r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L)
        } catch (_: Exception) {
        } finally {
            try { r.release() } catch (_: Exception) { }
        }
        return o
    }

    /** 為沒有封面的「檔案掃描歌曲」取出內嵌封面，存到快取資料夾；回傳是否有更新 */
    private suspend fun attachEmbeddedCovers(ctx: Context, list: MutableList<Song>): Boolean {
        val coverDir = File(ctx.cacheDir, "covers").also { it.mkdirs() }
        val byFolder = LinkedHashMap<String, MutableList<Int>>()
        list.forEachIndexed { i, s ->
            if (s.isFileOnly && s.artPath.isBlank()) {
                byFolder.getOrPut(FolderUtil.folderKey(s)) { mutableListOf() }.add(i)
            }
        }
        var changed = false
        for ((folder, indexes) in byFolder) {
            currentCoroutineContext().ensureActive()
            val out = File(coverDir, "${folder.hashCode()}.jpg")
            var art = if (out.exists()) out.absolutePath else ""
            if (art.isBlank() && folder !in coverMisses) {
                for (i in indexes.take(3)) {
                    val bytes = readEmbeddedPicture(list[i].path) ?: continue
                    try { out.writeBytes(bytes); art = out.absolutePath; break } catch (_: Exception) { }
                }
                if (art.isBlank()) coverMisses.add(folder)
            }
            if (art.isNotBlank()) {
                for (i in indexes) list[i] = list[i].copy(artPath = art)
                changed = true
            }
        }
        return changed
    }

    private fun readEmbeddedPicture(path: String): ByteArray? {
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(path)
            r.embeddedPicture
        } catch (_: Exception) {
            null
        } finally {
            try { r.release() } catch (_: Exception) { }
        }
    }
}
