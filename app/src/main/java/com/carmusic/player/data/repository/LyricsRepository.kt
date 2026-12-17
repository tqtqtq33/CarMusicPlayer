package com.carmusic.player.data.repository

import android.content.Context
import android.net.ConnectivityManager
import android.util.Log
import com.carmusic.player.data.api.LyricsApi
import com.carmusic.player.data.model.LrcLine
import com.carmusic.player.data.model.Song
import com.carmusic.player.util.FilenameQuery
import com.carmusic.player.util.LrcParser
import java.io.File

class LyricsRepository(private val context: Context) {

    private val api = LyricsApi()
    private val TAG = "LyricsRepo"

    sealed class LyricsState {
        data class Success(val lines: List<LrcLine>, val isSynced: Boolean) : LyricsState()
        object Loading : LyricsState()
        object NotFound : LyricsState()
        /** 離線且本機沒有已下載的歌詞 */
        object NoNetwork : LyricsState()
        data class Error(val message: String) : LyricsState()
    }

    /** 歌詞永久資料夾：/data/data/<pkg>/files/lyrics/<歌曲ID>.lrc（不會自動過期、不會被清快取刪除） */
    private val lyricsDir: File get() = File(context.filesDir, "lyrics").also { it.mkdirs() }
    private fun savedFile(song: Song) = File(lyricsDir, "${song.id}.lrc")

    // 舊版放在 cacheDir 的檔案，仍可讀取
    private fun legacyCacheFile(song: Song): File {
        val name = "${song.artist}_${song.title}"
            .replace(Regex("[^a-zA-Z0-9\\u4e00-\\u9fff_\\-]"), "_").take(80) + ".lrc"
        return File(context.cacheDir, "lyrics/$name")
    }

    fun hasSavedLyrics(song: Song) = savedFile(song).exists()

    /** 把使用者選定（或自動下載）的歌詞存進資料夾 */
    fun saveLyrics(song: Song, lrcText: String) {
        try { savedFile(song).writeText(lrcText) } catch (e: Exception) { Log.e(TAG, "存歌詞失敗: ${e.message}") }
    }

    fun parseText(text: String): List<LrcLine> {
        val parsed = LrcParser.parse(text)
        return if (parsed.lines.isNotEmpty()) parsed.lines else LrcParser.parsePlainText(text)
    }

    suspend fun getLyrics(song: Song): LyricsState {
        // 1. 同資料夾同名 .lrc
        readLocal(song)?.let { return it }

        // 2. 已下載保存的歌詞（離線可用）
        for (f in listOf(savedFile(song), legacyCacheFile(song))) {
            if (f.exists()) {
                val lines = parseText(f.readText())
                if (lines.isNotEmpty()) {
                    Log.d(TAG, "已保存歌詞命中: ${song.title}")
                    return LyricsState.Success(lines, lines.any { it.timeMs > 0 })
                }
            }
        }

        // 3. 沒有保存的歌詞 → 離線就提示「未下載」
        if (!isNetworkAvailable()) return LyricsState.NoNetwork

        // 4. 連線：依檔名搜尋 (歌手 歌名)，找不到再 (歌名 歌手)，最後才用 ID3 標籤
        return try {
            val q = FilenameQuery.from(song)
            fun pick(list: List<LyricsApi.LyricsResult>) = list.firstOrNull { it.hasSynced } ?: list.firstOrNull()
            var result = pick(api.searchLyrics(q.primary))
            if (result == null && q.fallback != null) result = pick(api.searchLyrics(q.fallback))
            if (result == null) {
                result = api.getLyrics(song.title, song.artist, song.album, song.durationSec)
            }
            val lrcText = result?.bestLyrics ?: return LyricsState.NotFound
            val lines = parseText(lrcText)
            if (lines.isEmpty()) return LyricsState.NotFound

            saveLyrics(song, lrcText)      // 下載後立刻保存，之後離線也能顯示
            LyricsState.Success(lines, result.hasSynced)
        } catch (e: Exception) {
            Log.e(TAG, "歌詞取得失敗: ${e.message}")
            LyricsState.Error(e.message ?: "網路錯誤")
        }
    }

    private fun readLocal(song: Song): LyricsState? {
        if (song.path.isBlank()) return null
        val f = File(song.path.substringBeforeLast('.') + ".lrc")
        if (!f.exists()) return null
        val lines = parseText(f.readText())
        return if (lines.isNotEmpty()) LyricsState.Success(lines, lines.any { it.timeMs > 0 }) else null
    }

    private fun isNetworkAvailable(): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager?
        return try { cm?.activeNetwork != null } catch (_: Exception) { false }
    }
}
