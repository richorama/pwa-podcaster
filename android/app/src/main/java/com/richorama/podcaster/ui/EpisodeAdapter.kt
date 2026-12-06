package com.richorama.podcaster.ui

import android.content.res.ColorStateList
import android.graphics.Color
import android.text.Html
import android.text.TextUtils
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.richorama.podcaster.R
import com.richorama.podcaster.model.DownloadState
import com.richorama.podcaster.model.Episode
import java.text.DateFormat
import java.util.Date

class EpisodeAdapter(
    private val onPlay: (Episode) -> Unit,
    private val onDownload: (Episode) -> Unit,
    private val onDeleteDownload: (Episode) -> Unit,
) : RecyclerView.Adapter<EpisodeAdapter.Holder>() {
    private var items: List<Episode> = emptyList()

    fun submit(items: List<Episode>) {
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
                setMargins(context.dp(12), context.dp(5), context.dp(12), context.dp(5))
            }
        }
        val content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(context.dp(16), context.dp(14), context.dp(16), context.dp(14))
        }
        val title = TextView(context).apply {
            setTextColor(Color.WHITE)
            textSize = 16f
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        val description = TextView(context).apply {
            setTextColor(Color.rgb(148, 163, 184))
            textSize = 12f
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, 0, 0, context.dp(6))
        }
        val metadata = TextView(context).apply {
            setTextColor(Color.rgb(148, 163, 184))
            textSize = 12f
            setPadding(0, context.dp(5), 0, context.dp(7))
        }
        val progress = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
        }
        val controls = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val play = MaterialButton(context).apply {
            text = "Play"
            setIconResource(R.drawable.ic_play)
            minimumWidth = 0
            setPadding(context.dp(16), 0, context.dp(16), 0)
        }
        val downloadStatus = TextView(context).apply {
            setTextColor(Color.rgb(148, 163, 184))
            textSize = 12f
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(context.dp(8), 0, 0, 0)
        }
        val download = MaterialButton(context).apply {
            setIconResource(R.drawable.ic_download)
            minimumWidth = 0
            setPadding(0, 0, 0, 0)
            iconGravity = MaterialButton.ICON_GRAVITY_TEXT_START
            iconTint = ColorStateList.valueOf(Color.WHITE)
            backgroundTintList = ColorStateList.valueOf(Color.TRANSPARENT)
            insetTop = 0
            insetBottom = 0
        }
        controls.addView(play, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, context.dp(48)))
        controls.addView(downloadStatus, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        controls.addView(download, LinearLayout.LayoutParams(context.dp(48), context.dp(48)))
        content.addView(title)
        content.addView(metadata)
        content.addView(description)
        content.addView(progress)
        content.addView(controls)
        root.addView(content)
        return Holder(root, title, metadata, description, progress, play, downloadStatus, download)
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val episode = items[position]
        holder.title.text = episode.title
        val date = if (episode.publishedAt > 0) {
            DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(episode.publishedAt))
        } else {
            ""
        }
        val duration = if (episode.durationSeconds > 0) {
            " • ${episode.durationSeconds / 60} min"
        } else {
            ""
        }
        val state = when {
            episode.completed -> " • Played"
            episode.playbackPositionMs > 0 -> " • In progress"
            else -> ""
        }
        holder.metadata.text = "${episode.podcastTitle} • $date$duration$state"
        holder.description.text = Html.fromHtml(episode.description, Html.FROM_HTML_MODE_COMPACT).toString().trim()
        holder.description.visibility = if (holder.description.text.isBlank()) {
            android.view.View.GONE
        } else {
            android.view.View.VISIBLE
        }
        val percent = if (episode.durationSeconds > 0) {
            ((episode.playbackPositionMs / 1000.0) / episode.durationSeconds * 100)
                .toInt().coerceIn(0, 100)
        } else {
            0
        }
        holder.progress.progress = percent
        holder.progress.visibility = if (percent > 0) android.view.View.VISIBLE else android.view.View.GONE
        holder.play.setOnClickListener { onPlay(episode) }
        holder.downloadStatus.text = when (episode.downloadState) {
            DownloadState.QUEUED -> "Queued"
            DownloadState.DOWNLOADING -> "Downloading"
            DownloadState.DOWNLOADED -> "Downloaded"
            DownloadState.FAILED -> "Retry"
            DownloadState.NONE -> "Download"
        }
        holder.download.apply {
            contentDescription = when (episode.downloadState) {
                DownloadState.QUEUED -> "Download queued"
                DownloadState.DOWNLOADING -> "Downloading"
                DownloadState.DOWNLOADED -> "Remove download"
                DownloadState.FAILED -> "Retry download"
                DownloadState.NONE -> "Download episode"
            }
            setIconResource(
                if (episode.downloadState == DownloadState.DOWNLOADED) R.drawable.ic_delete
                else R.drawable.ic_download
            )
            isEnabled = episode.downloadState !in setOf(
                DownloadState.QUEUED,
                DownloadState.DOWNLOADING
            )
            setOnClickListener {
                if (episode.downloadState == DownloadState.DOWNLOADED) {
                    onDeleteDownload(episode)
                } else {
                    onDownload(episode)
                }
            }
        }
    }

    override fun getItemCount(): Int = items.size

    class Holder(
        root: MaterialCardView,
        val title: TextView,
        val metadata: TextView,
        val description: TextView,
        val progress: ProgressBar,
        val play: MaterialButton,
        val downloadStatus: TextView,
        val download: MaterialButton,
    ) : RecyclerView.ViewHolder(root)
}
