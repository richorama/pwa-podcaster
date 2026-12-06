package com.richorama.podcaster.ui

import android.graphics.Color
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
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
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(context.dp(16), context.dp(14), context.dp(16), context.dp(14))
            setBackgroundColor(Color.rgb(30, 41, 59))
            layoutParams = ViewGroup.MarginLayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                setMargins(context.dp(12), context.dp(5), context.dp(12), context.dp(5))
            }
        }
        val title = TextView(context).apply {
            setTextColor(Color.WHITE)
            textSize = 16f
            maxLines = 2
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
        }
        val play = Button(context).apply { text = "Play" }
        val download = Button(context)
        controls.addView(play)
        controls.addView(download)
        root.addView(title)
        root.addView(metadata)
        root.addView(progress)
        root.addView(controls)
        return Holder(root, title, metadata, progress, play, download)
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
        val percent = if (episode.durationSeconds > 0) {
            ((episode.playbackPositionMs / 1000.0) / episode.durationSeconds * 100)
                .toInt().coerceIn(0, 100)
        } else {
            0
        }
        holder.progress.progress = percent
        holder.progress.visibility = if (percent > 0) android.view.View.VISIBLE else android.view.View.GONE
        holder.play.setOnClickListener { onPlay(episode) }
        holder.download.apply {
            text = when (episode.downloadState) {
                DownloadState.QUEUED -> "Queued"
                DownloadState.DOWNLOADING -> "Downloading"
                DownloadState.DOWNLOADED -> "Remove"
                DownloadState.FAILED -> "Retry"
                DownloadState.NONE -> "Download"
            }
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
        root: LinearLayout,
        val title: TextView,
        val metadata: TextView,
        val progress: ProgressBar,
        val play: Button,
        val download: Button,
    ) : RecyclerView.ViewHolder(root)
}
