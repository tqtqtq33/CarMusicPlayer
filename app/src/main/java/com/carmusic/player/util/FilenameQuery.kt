package com.carmusic.player.util

import com.carmusic.player.data.model.Song

/** 從檔名「01. 歌手-歌名 未知演奏者」解析出搜尋關鍵字 */
object FilenameQuery {

    data class Query(val primary: String, val fallback: String?)

    fun from(song: Song): Query {
        val raw = song.path.substringAfterLast("/").substringBeforeLast(".")
            .ifBlank { song.title }

        // 移除開頭曲序「01.」「02、」
        val noIndex = raw.trim().replace(Regex("^\\d+\\s*[.、。\\-_)]*\\s*"), "").trim()

        // 移除結尾「未知演奏者」等無意義字樣
        val cleaned = noIndex
            .replace(Regex("\\s*[\\(（\\[]?\\s*(未知的?演奏者|未知的?藝術家|未知歌手|unknown artist|unknown)\\s*[\\)）\\]]?\\s*$", RegexOption.IGNORE_CASE), "")
            .trim()

        val dash = cleaned.indexOfFirst { it == '-' || it == '－' || it == '—' || it == '–' }
        return if (dash > 0 && dash < cleaned.length - 1) {
            val artist = cleaned.substring(0, dash).trim()
            val title = cleaned.substring(dash + 1).trim()
            Query(primary = "$artist $title", fallback = "$title $artist")
        } else {
            val artistOk = song.artist.isNotBlank() && !song.artist.startsWith("未知")
            Query(
                primary = cleaned.ifBlank { song.title },
                fallback = if (artistOk) "${song.title} ${song.artist}" else null
            )
        }
    }
}
