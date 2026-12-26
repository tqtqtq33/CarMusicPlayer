package com.carmusic.player.util

import android.icu.text.Collator
import android.icu.text.RuleBasedCollator
import android.icu.util.ULocale
import com.carmusic.player.data.model.Song

object FolderUtil {

    data class FolderItem(val key: String, val name: String, val songs: List<Song>)

    /** 以「完整資料夾路徑」分組，避免不同位置的同名資料夾被混在一起 */
    fun folderKey(s: Song): String =
        if (s.path.contains('/')) s.path.substringBeforeLast('/')
        else s.folder.ifBlank { "其他" }

    fun folderName(key: String): String = key.substringAfterLast('/').ifBlank { key }

    fun fileName(s: Song): String = s.path.substringAfterLast('/').ifBlank { s.title }

    private val chunkRegex = Regex("\\d+|\\D+")

    /** 備用：自然排序（ICU 不可用時才使用） */
    fun compareNatural(a: String, b: String): Int {
        val ca = chunkRegex.findAll(a.lowercase()).map { it.value }.toList()
        val cb = chunkRegex.findAll(b.lowercase()).map { it.value }.toList()
        val n = minOf(ca.size, cb.size)
        for (i in 0 until n) {
            val x = ca[i]
            val y = cb[i]
            val nx = x.toLongOrNull()
            val ny = y.toLongOrNull()
            val c = if (nx != null && ny != null) nx.compareTo(ny) else x.compareTo(y)
            if (c != 0) return c
        }
        return ca.size.compareTo(cb.size)
    }

    /**
     * 排序規則（ICU，繁體中文「筆畫」排序）：
     *  數字 → 英文字母 A→Z → 中文依筆畫由少到多；
     *  數字依大小比較（2 排在 10 前面）。
     */
    private val nameComparator: Comparator<String> by lazy {
        try {
            val c = Collator.getInstance(ULocale("zh_TW@collation=stroke"))
            if (c is RuleBasedCollator) c.setNumericCollation(true)
            Comparator<String> { a, b -> c.compare(a, b) }
        } catch (e: Throwable) {
            Comparator<String> { a, b -> compareNatural(a, b) }
        }
    }

    fun compareName(a: String, b: String): Int {
        val c = nameComparator.compare(a, b)
        return if (c != 0) c else a.compareTo(b)
    }

    /** 資料夾內的播放順序 = 檔名順序（01. → 02. → … → 10.） */
    val songComparator: Comparator<Song> = Comparator { a, b ->
        compareName(fileName(a), fileName(b))
    }

    /** 搜尋結果：先依資料夾名稱，再依檔名 */
    val searchOrder: Comparator<Song> = Comparator { a, b ->
        val c = compareName(folderName(folderKey(a)), folderName(folderKey(b)))
        if (c != 0) c else songComparator.compare(a, b)
    }

    fun buildFolders(all: List<Song>): List<FolderItem> =
        all.groupBy { folderKey(it) }
            .map { (key, list) -> FolderItem(key, folderName(key), list.sortedWith(songComparator)) }
            .sortedWith(Comparator<FolderItem> { a, b ->
                val c = compareName(a.name, b.name)
                if (c != 0) c else a.key.compareTo(b.key)
            })

    fun songsInFolder(all: List<Song>, key: String): List<Song> =
        all.filter { folderKey(it) == key }.sortedWith(songComparator)
}
