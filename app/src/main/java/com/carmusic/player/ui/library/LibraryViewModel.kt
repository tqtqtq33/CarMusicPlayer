package com.carmusic.player.ui.library

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import com.carmusic.player.data.model.Song
import com.carmusic.player.data.repository.MusicLibrary
import com.carmusic.player.util.FolderUtil

class LibraryViewModel(private val app: Application) : AndroidViewModel(app) {

    /** 搜尋結果（沒有輸入關鍵字時為空） */
    private val _songs = MutableLiveData<List<Song>>(emptyList())
    val songs: LiveData<List<Song>> = _songs

    val folders: LiveData<List<FolderUtil.FolderItem>> = MusicLibrary.folders
    val loading: LiveData<Boolean> = MusicLibrary.loading
    val message: LiveData<String?> = MusicLibrary.message

    val all: List<Song> get() = MusicLibrary.all
    val hasLoaded: Boolean get() = MusicLibrary.hasLoaded

    fun start() = MusicLibrary.start(app)
    fun refresh() = MusicLibrary.refresh(app)
    fun reloadIfStale() = MusicLibrary.reloadIfStale(app)
    fun clearMessage() = MusicLibrary.clearMessage()

    /** 搜尋歌名、藝術家、專輯、資料夾名稱、檔名 */
    fun search(query: String) {
        val q = query.trim()
        if (q.isEmpty()) {
            _songs.value = emptyList()
            return
        }
        _songs.value = MusicLibrary.all.filter { s ->
            s.title.contains(q, true) ||
            s.artist.contains(q, true) ||
            s.album.contains(q, true) ||
            FolderUtil.folderName(FolderUtil.folderKey(s)).contains(q, true) ||
            FolderUtil.fileName(s).contains(q, true)
        }.sortedWith(FolderUtil.searchOrder)
    }
}
