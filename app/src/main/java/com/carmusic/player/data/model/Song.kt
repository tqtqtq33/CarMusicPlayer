package com.carmusic.player.data.model

import android.net.Uri
import android.os.Parcelable
import kotlinx.parcelize.Parcelize
import java.io.File

@Parcelize
data class Song(
    val id: Long,
    val title: String,
    val artist: String,
    val album: String,
    val albumId: Long,
    val path: String,
    val uriString: String,
    val durationMs: Long,
    val fileSizeBytes: Long,
    val mimeType: String,
    val year: Int = 0,
    val folder: String = "",
    /** 媒體庫沒有收錄的歌曲：資料夾內的封面圖（cover.jpg 等）或內嵌封面的快取檔 */
    val artPath: String = ""
) : Parcelable {

    val uri: Uri get() = Uri.parse(uriString)

    val durationSec: Int get() = (durationMs / 1000).toInt()

    /** id 為負數 = 媒體庫沒有收錄、由檔案掃描補上的歌曲 */
    val isFileOnly: Boolean get() = id < -1L

    val albumArtUri: Uri
        get() = if (artPath.isNotBlank()) Uri.fromFile(File(artPath))
        else Uri.parse("content://media/external/audio/albumart/$albumId")

    val format: String
        get() = when {
            mimeType.contains("flac", ignoreCase = true) -> "FLAC"
            mimeType.contains("wav", ignoreCase = true)  -> "WAV"
            mimeType.contains("mp3", ignoreCase = true)  -> "MP3"
            mimeType.contains("mpeg", ignoreCase = true) -> "MP3"
            mimeType.contains("aac", ignoreCase = true)  -> "AAC"
            mimeType.contains("mp4", ignoreCase = true)  -> "M4A"
            mimeType.contains("ogg", ignoreCase = true)  -> "OGG"
            mimeType.contains("opus", ignoreCase = true) -> "OPUS"
            else -> mimeType.substringAfterLast("/").uppercase().take(5)
        }

    val isLossless: Boolean
        get() = mimeType.contains("flac", ignoreCase = true) ||
                mimeType.contains("wav", ignoreCase = true)

    fun formatFileSize(): String {
        val mb = fileSizeBytes / (1024.0 * 1024.0)
        return if (mb >= 1) "%.1f MB".format(mb)
        else "${fileSizeBytes / 1024} KB"
    }
}
