package com.carmusic.player.ui.library

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.carmusic.player.R
import com.carmusic.player.databinding.ItemFolderBinding
import com.carmusic.player.util.FolderUtil

class FolderAdapter(
    private val onClick: (FolderUtil.FolderItem) -> Unit
) : RecyclerView.Adapter<FolderAdapter.VH>() {

    private var items: List<FolderUtil.FolderItem> = emptyList()

    fun submit(list: List<FolderUtil.FolderItem>) {
        items = list
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        VH(ItemFolderBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun getItemCount() = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val item = items[position]
        holder.b.tvFolderName.text = item.name
        holder.b.tvFolderCount.text = "${item.songs.size} 首歌曲"
        Glide.with(holder.b.root.context)
            .load(item.songs.first().albumArtUri)
            .placeholder(R.drawable.ic_folder)
            .error(R.drawable.ic_folder)
            .into(holder.b.ivCover)
        holder.b.root.setOnClickListener {
            val pos = holder.bindingAdapterPosition
            if (pos != RecyclerView.NO_POSITION) onClick(items[pos])
        }
    }

    class VH(val b: ItemFolderBinding) : RecyclerView.ViewHolder(b.root)
}
