package com.richorama.podcaster.ui

import android.graphics.Color
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.richorama.podcaster.model.Podcast

class PodcastAdapter(
    private val onClick: (Podcast) -> Unit,
) : RecyclerView.Adapter<PodcastAdapter.Holder>() {
    private var items: List<Podcast> = emptyList()

    fun submit(items: List<Podcast>) {
        this.items = items
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val context = parent.context
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(context.dp(18), context.dp(16), context.dp(18), context.dp(16))
            setBackgroundColor(Color.rgb(30, 41, 59))
            layoutParams = ViewGroup.MarginLayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                setMargins(context.dp(12), context.dp(6), context.dp(12), context.dp(6))
            }
        }
        val title = TextView(context).apply {
            setTextColor(Color.WHITE)
            textSize = 17f
            gravity = Gravity.START
        }
        val description = TextView(context).apply {
            setTextColor(Color.rgb(148, 163, 184))
            textSize = 13f
            maxLines = 2
            setPadding(0, context.dp(6), 0, 0)
        }
        root.addView(title)
        root.addView(description)
        return Holder(root, title, description)
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val podcast = items[position]
        holder.title.text = podcast.title
        holder.description.text = podcast.description.replace(Regex("<[^>]+>"), "")
        holder.itemView.setOnClickListener { onClick(podcast) }
    }

    override fun getItemCount(): Int = items.size

    class Holder(
        root: LinearLayout,
        val title: TextView,
        val description: TextView,
    ) : RecyclerView.ViewHolder(root)
}

internal fun android.content.Context.dp(value: Int): Int =
    (value * resources.displayMetrics.density).toInt()
