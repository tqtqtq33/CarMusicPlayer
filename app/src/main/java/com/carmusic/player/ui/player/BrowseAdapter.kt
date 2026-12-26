package com.carmusic.player.ui.player

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import com.carmusic.player.R
import com.carmusic.player.databinding.ItemBrowseBinding

/** 右側面板：資料夾清單 或 某資料夾內的歌曲清單 */
class BrowseAdapter(
    private val onFolder: (String) -> Unit,
    private val onSong: (Int) -> Unit
) : RecyclerView.Adapter<BrowseAdapter.VH>() {

    data class Item(
        val name: String,
        val sub: String,
        val isFolder: Boolean,
        val folderKey: String = "",
        val songIndex: Int = -1
    )

    private var items: List<Item> = emptyList()
    private var playingIndex: Int = -1

    fun submit(list: List<Item>) { items = list; notifyDataSetChanged() }
    fun setPlayingIndex(index: Int) { playingIndex = index; notifyDataSetChanged() }
    fun positionOfSong(index: Int): Int = items.indexOfFirst { !it.isFolder && it.songIndex == index }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        VH(ItemBrowseBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun getItemCount() = items.size

    override fun onBindViewHolder(h: VH, position: Int) {
        val it = items[position]
        val ctx = h.b.root.context
        h.b.tvName.text = it.name
        h.b.tvSub.text = it.sub
        h.b.ivIcon.setImageResource(if (it.isFolder) R.drawable.ic_folder else R.drawable.ic_music_note_large)
        val playing = !it.isFolder && it.songIndex == playingIndex
        h.b.tvName.setTextColor(ContextCompat.getColor(ctx, if (playing) R.color.accent else R.color.text_primary))
        h.b.root.setBackgroundColor(if (playing) 0x221DB954 else 0x00000000)
        h.b.root.setOnClickListener {
            if (items[h.bindingAdapterPosition].isFolder) onFolder(items[h.bindingAdapterPosition].folderKey)
            else onSong(items[h.bindingAdapterPosition].songIndex)
        }
    }

    class VH(val b: ItemBrowseBinding) : RecyclerView.ViewHolder(b.root)
}
