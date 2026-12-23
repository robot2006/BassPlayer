package com.bassplayer

import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import java.util.Locale

data class QueueEntry(
    val queueIndex: Int,
    val song: Song,
    val isCurrent: Boolean,
    val isPast: Boolean
)

/**
 * Lightweight queue adapter. Dragging only mutates this in-memory list and calls
 * notifyItemMoved; the playback service is updated once when the drag ends.
 */
class QueueAdapter(
    entries: List<QueueEntry>,
    private val english: Boolean,
    private val onPlay: (Int) -> Unit,
    private val onRemove: (Int) -> Unit,
    private val onStartDrag: (RecyclerView.ViewHolder) -> Unit
) : RecyclerView.Adapter<QueueAdapter.QueueHolder>() {

    private val items = entries.toMutableList()

    init {
        setHasStableIds(true)
    }

    override fun getItemId(position: Int): Long = items[position].queueIndex.toLong()

    fun entryAt(position: Int): QueueEntry? = items.getOrNull(position)

    fun move(fromPosition: Int, toPosition: Int) {
        if (fromPosition !in items.indices || toPosition !in items.indices) return
        items.add(toPosition, items.removeAt(fromPosition))
        notifyItemMoved(fromPosition, toPosition)
    }

    fun removeAt(position: Int) {
        if (position !in items.indices) return
        items.removeAt(position)
        notifyItemRemoved(position)
    }

    fun currentOrder(): List<Int> = items.map { it.queueIndex }

    class QueueHolder(view: View) : RecyclerView.ViewHolder(view) {
        val root: View = view
        val cover: ImageView = view.findViewById(R.id.queueCover)
        val title: TextView = view.findViewById(R.id.queueTitle)
        val artist: TextView = view.findViewById(R.id.queueArtist)
        val duration: TextView = view.findViewById(R.id.queueDuration)
        val remove: ImageButton = view.findViewById(R.id.queueRemove)
        val handle: ImageView = view.findViewById(R.id.queueDragHandle)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): QueueHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_queue, parent, false)
        return QueueHolder(view)
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: QueueHolder, position: Int) {
        val entry = items[position]
        val context = holder.itemView.context
        val editable = !entry.isCurrent && !entry.isPast

        holder.title.text = if (entry.isCurrent) "▶  ${entry.song.title}" else entry.song.title
        holder.artist.text = entry.song.artist
        holder.duration.text = formatTime(entry.song.durationMs)
        holder.title.setTextColor(
            ContextCompat.getColor(
                context,
                if (entry.isCurrent) R.color.green_bright else R.color.text
            )
        )
        holder.root.alpha = if (entry.isPast) 0.45f else 1f
        holder.root.isActivated = entry.isCurrent

        // Small cached thumbnail, decoded off the main thread by AlbumArtLoader.
        AlbumArtLoader.bind(holder.cover, entry.song, 96)

        holder.remove.visibility = if (editable) View.VISIBLE else View.GONE
        holder.handle.visibility = if (editable) View.VISIBLE else View.INVISIBLE
        holder.remove.contentDescription = if (english) "Remove from queue" else "Eltávolítás a sorból"
        holder.handle.contentDescription = if (english) "Drag to reorder" else "Húzd az átrendezéshez"

        holder.root.setOnClickListener {
            val currentPosition = holder.bindingAdapterPosition
            if (currentPosition != RecyclerView.NO_POSITION && editable) onPlay(currentPosition)
        }
        holder.remove.setOnClickListener {
            val currentPosition = holder.bindingAdapterPosition
            if (currentPosition != RecyclerView.NO_POSITION) onRemove(currentPosition)
        }
        holder.root.setOnLongClickListener {
            if (editable) {
                onStartDrag(holder)
                true
            } else {
                false
            }
        }
        holder.handle.setOnTouchListener { _, event ->
            if (editable && event.actionMasked == MotionEvent.ACTION_DOWN) {
                onStartDrag(holder)
                true
            } else {
                false
            }
        }
    }

    private fun formatTime(ms: Long): String {
        val totalSeconds = ms / 1000
        val hours = totalSeconds / 3600
        val minutes = (totalSeconds % 3600) / 60
        val seconds = totalSeconds % 60
        return if (hours > 0) {
            String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(Locale.US, "%d:%02d", minutes, seconds)
        }
    }
}
