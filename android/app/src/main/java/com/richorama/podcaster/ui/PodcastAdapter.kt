package com.richorama.podcaster.ui

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.google.android.material.card.MaterialCardView
import com.richorama.podcaster.R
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
        val root = MaterialCardView(context).apply {
            radius = context.dp(16).toFloat()
            cardElevation = 0f
            setCardBackgroundColor(Color.rgb(30, 41, 59))
            strokeWidth = 0
            layoutParams = ViewGroup.MarginLayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                setMargins(context.dp(12), context.dp(6), context.dp(12), context.dp(6))
            }
        }
        val content = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(context.dp(14), context.dp(14), context.dp(14), context.dp(14))
        }
        val artwork = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            contentDescription = null
            background = GradientDrawable().apply {
                setColor(Color.rgb(51, 65, 85))
                cornerRadius = context.dp(12).toFloat()
            }
            clipToOutline = true
        }
        val text = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(context.dp(14), 0, 0, 0)
        }
        val title = TextView(context).apply {
            setTextColor(Color.WHITE)
            textSize = 17f
            gravity = Gravity.START
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        val description = TextView(context).apply {
            setTextColor(Color.rgb(148, 163, 184))
            textSize = 13f
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(0, context.dp(6), 0, 0)
        }
        text.addView(title)
        text.addView(description)
        content.addView(artwork, LinearLayout.LayoutParams(context.dp(72), context.dp(72)))
        content.addView(text, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(content)
        return Holder(root, title, description, artwork)
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val podcast = items[position]
        holder.title.text = podcast.title
        holder.description.text = podcast.description.replace(Regex("<[^>]+>"), "")
        holder.artwork.load(podcast.artworkUrl) {
            placeholder(R.drawable.ic_play)
            error(R.drawable.ic_play)
            crossfade(true)
        }
        holder.itemView.setOnClickListener { onClick(podcast) }
    }

    override fun getItemCount(): Int = items.size

    class Holder(
        root: MaterialCardView,
        val title: TextView,
        val description: TextView,
        val artwork: ImageView,
    ) : RecyclerView.ViewHolder(root)
}

internal fun android.content.Context.dp(value: Int): Int =
    (value * resources.displayMetrics.density).toInt()
