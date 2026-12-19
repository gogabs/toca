package app.toca

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView

/** Uma linha da lista: ou uma faixa, ou um grupo (álbum/pasta). */
data class Row(
    val id: String,
    val title: String,
    val subtitle: String,
    val spoken: String,
    val icon: Int,
    val track: Track?,
    val groupKey: String?,
)

class RowAdapter(private val onClick: (Row) -> Unit, private val onLongClick: ((Row) -> Unit)? = null) : ListAdapter<Row, RowAdapter.VH>(Diff) {

    var playingId: String? = null
        set(value) {
            if (field != value) {
                field = value
                notifyDataSetChanged()
            }
        }

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val icon: ImageView = v.findViewById(R.id.icon)
        val title: TextView = v.findViewById(R.id.title)
        val subtitle: TextView = v.findViewById(R.id.subtitle)
        val playing: ImageView = v.findViewById(R.id.playing)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
        VH(LayoutInflater.from(parent.context).inflate(R.layout.item_row, parent, false))

    override fun onBindViewHolder(h: VH, position: Int) {
        val row = getItem(position)
        val isPlaying = row.track != null && row.id == playingId
        h.icon.setImageResource(row.icon)
        h.title.text = row.title
        h.subtitle.text = row.subtitle
        h.subtitle.visibility = if (row.subtitle.isBlank()) View.GONE else View.VISIBLE
        h.playing.visibility = if (isPlaying) View.VISIBLE else View.GONE
        val ctx = h.itemView.context
        h.itemView.contentDescription = row.spoken
        h.itemView.setOnClickListener { onClick(row) }
        h.itemView.setOnLongClickListener(onLongClick?.let { f -> View.OnLongClickListener { f(row); true } })
        ViewCompat.setStateDescription(h.itemView, if (isPlaying) ctx.getString(R.string.now_playing_suffix) else null)
    }

    private object Diff : DiffUtil.ItemCallback<Row>() {
        override fun areItemsTheSame(a: Row, b: Row) = a.id == b.id
        override fun areContentsTheSame(a: Row, b: Row) = a == b
    }
}
