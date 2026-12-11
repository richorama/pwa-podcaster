package com.richorama.podcaster

import android.Manifest
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Html
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.LinearInterpolator
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.work.WorkInfo
import androidx.work.WorkManager
import coil.load
import com.google.common.util.concurrent.ListenableFuture
import com.google.android.material.button.MaterialButton
import com.google.android.material.floatingactionbutton.FloatingActionButton
import com.richorama.podcaster.download.EpisodeDownloadWorker
import com.richorama.podcaster.model.DownloadState
import com.richorama.podcaster.model.Episode
import com.richorama.podcaster.model.Podcast
import com.richorama.podcaster.playback.PodcastPlaybackService
import com.richorama.podcaster.ui.EpisodeAdapter
import com.richorama.podcaster.ui.LivePlayback
import com.richorama.podcaster.ui.PodcastAdapter
import com.richorama.podcaster.ui.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class MainActivity : AppCompatActivity() {
    private lateinit var app: PodcasterApplication
    private lateinit var titleView: TextView
    private lateinit var backButton: MaterialButton
    private lateinit var primaryButton: MaterialButton
    private lateinit var secondaryButton: MaterialButton
    private lateinit var addButton: FloatingActionButton
    private lateinit var podcastHeader: LinearLayout
    private lateinit var podcastArtwork: ImageView
    private lateinit var podcastDescription: TextView
    private lateinit var emptyState: TextView
    private lateinit var recycler: RecyclerView
    private lateinit var playerPanel: LinearLayout
    private lateinit var playerTitle: TextView
    private lateinit var seekBar: SeekBar
    private lateinit var playPauseButton: MaterialButton
    private lateinit var speedButton: Button
    private lateinit var playerTime: TextView

    private val podcastAdapter = PodcastAdapter(::showPodcast)
    private val episodeAdapter = EpisodeAdapter(::playEpisode, ::downloadEpisode, ::deleteDownload)
    private var currentPodcast: Podcast? = null
    private var showingAllEpisodes = false
    private var mediaController: MediaController? = null
    private var controllerFuture: ListenableFuture<MediaController>? = null
    private val handler = Handler(Looper.getMainLooper())
    private val speeds = floatArrayOf(1f, 1.25f, 1.5f, 2f)
    private var speedIndex = 2
    private var userSeeking = false
    private var episodeLoadGeneration = 0
    private var playRequestGeneration = 0
    private var isRefreshing = false
    private var refreshAnimator: ObjectAnimator? = null
    private val navigateBack = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            showPodcasts()
        }
    }

    private val updatePlayer = object : Runnable {
        override fun run() {
            renderPlayer()
            handler.postDelayed(this, 1_000)
        }
    }

    private val notificationPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        onBackPressedDispatcher.addCallback(this, navigateBack)
        app = application as PodcasterApplication
        setContentView(createContentView())
        requestNotificationPermission()
        showPodcasts()
        showCrashReport()
    }

    override fun onStart() {
        super.onStart()
        connectController()
        updateRefreshIndicator()
        handler.post(updatePlayer)
    }

    override fun onStop() {
        refreshAnimator?.cancel()
        refreshAnimator = null
        primaryButton.rotation = 0f
        playRequestGeneration++
        handler.removeCallbacks(updatePlayer)
        controllerFuture?.let(MediaController::releaseFuture)
        controllerFuture = null
        mediaController = null
        super.onStop()
    }

    private fun createContentView(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(15, 23, 42))
        }
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        val toolbar = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(8), dp(8), dp(8))
            setBackgroundColor(Color.rgb(15, 23, 42))
        }
        backButton = MaterialButton(this).apply {
            setIconResource(R.drawable.ic_arrow_back)
            contentDescription = "Back"
            visibility = View.GONE
            setOnClickListener { showPodcasts() }
        }
        titleView = TextView(this).apply {
            text = getString(R.string.app_name)
            textSize = 20f
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setTextColor(Color.WHITE)
            setPadding(dp(10), 0, dp(10), 0)
        }
        primaryButton = MaterialButton(this)
        secondaryButton = MaterialButton(this)
        listOf(backButton, primaryButton, secondaryButton).forEach {
            it.minimumWidth = dp(48)
            it.setPadding(0, 0, 0, 0)
            it.iconGravity = MaterialButton.ICON_GRAVITY_TEXT_START
            it.iconTint = ColorStateList.valueOf(Color.WHITE)
            it.backgroundTintList = ColorStateList.valueOf(Color.TRANSPARENT)
            it.insetTop = 0
            it.insetBottom = 0
        }
        val titleColumn = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(titleView)
            addView(TextView(context).apply {
                text = "v${BuildConfig.VERSION_NAME}"
                textSize = 11f
                setTextColor(Color.rgb(148, 163, 184))
                setPadding(dp(10), 0, 0, 0)
            })
        }
        toolbar.addView(backButton, LinearLayout.LayoutParams(dp(48), dp(48)))
        toolbar.addView(
            titleColumn,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )
        toolbar.addView(secondaryButton, LinearLayout.LayoutParams(dp(48), dp(48)))
        toolbar.addView(primaryButton, LinearLayout.LayoutParams(dp(48), dp(48)))

        podcastHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), dp(4), dp(20), dp(12))
            visibility = View.GONE
        }
        podcastArtwork = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            contentDescription = null
            background = GradientDrawable().apply {
                setColor(Color.rgb(51, 65, 85))
                cornerRadius = dp(12).toFloat()
            }
            clipToOutline = true
        }
        podcastDescription = TextView(this).apply {
            textSize = 13f
            setTextColor(Color.rgb(148, 163, 184))
            maxLines = 3
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(dp(14), 0, 0, 0)
        }
        podcastHeader.addView(podcastArtwork, LinearLayout.LayoutParams(dp(72), dp(72)))
        podcastHeader.addView(
            podcastDescription,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )

        recycler = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@MainActivity)
            setBackgroundColor(Color.rgb(15, 23, 42))
            clipToPadding = false
        }
        addButton = FloatingActionButton(this).apply {
            setImageResource(R.drawable.ic_add)
            contentDescription = "Add podcast"
            setOnClickListener { showAddFeedDialog() }
        }
        emptyState = TextView(this).apply {
            text = getString(R.string.empty_podcasts)
            textSize = 16f
            gravity = Gravity.CENTER
            setTextColor(Color.rgb(148, 163, 184))
            setPadding(dp(24), dp(24), dp(24), dp(24))
            visibility = View.GONE
        }
        val content = FrameLayout(this).apply {
            addView(recycler, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            ))
            addView(emptyState, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            ))
            addView(addButton, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.END
            ).apply {
                setMargins(dp(16), dp(16), dp(16), dp(16))
            })
        }
        playerPanel = createPlayerPanel()
        root.addView(toolbar)
        root.addView(podcastHeader)
        root.addView(
            content,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        )
        root.addView(playerPanel)
        return root
    }

    private fun createPlayerPanel(): LinearLayout {
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(dp(12), dp(8), dp(12), dp(10))
            setBackgroundColor(Color.rgb(30, 41, 59))
        }
        playerTitle = TextView(this).apply {
            textSize = 14f
            setTextColor(Color.WHITE)
            maxLines = 1
        }
        seekBar = SeekBar(this).apply {
            max = 1000
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) = Unit
                override fun onStartTrackingTouch(seekBar: SeekBar?) {
                    userSeeking = true
                }
                override fun onStopTrackingTouch(seekBar: SeekBar?) {
                    val controller = mediaController
                    if (controller != null && controller.duration > 0 && seekBar != null) {
                        controller.seekTo(controller.duration * seekBar.progress / seekBar.max)
                    }
                    userSeeking = false
                }
            })
        }
        playerTime = TextView(this).apply {
            textSize = 12f
            setTextColor(Color.rgb(203, 213, 225))
            gravity = Gravity.END
        }
        val controls = LinearLayout(this).apply { gravity = Gravity.CENTER }
        val rewind = MaterialButton(this).apply {
            text = "30"
            setIconResource(R.drawable.ic_replay_30)
            contentDescription = "Rewind 30 seconds"
            setOnClickListener {
                mediaController?.let { it.seekTo((it.currentPosition - 30_000).coerceAtLeast(0)) }
            }
        }
        playPauseButton = MaterialButton(this).apply {
            setIconResource(R.drawable.ic_play)
            contentDescription = "Play"
            setOnClickListener {
                mediaController?.let { if (it.isPlaying) it.pause() else it.play() }
            }
        }
        val forward = MaterialButton(this).apply {
            text = "30"
            setIconResource(R.drawable.ic_forward_30)
            contentDescription = "Forward 30 seconds"
            setOnClickListener {
                mediaController?.let {
                    val duration = it.duration.takeIf { value -> value > 0 } ?: Long.MAX_VALUE
                    it.seekTo((it.currentPosition + 30_000).coerceAtMost(duration))
                }
            }
        }
        speedButton = MaterialButton(this).apply {
            text = "1.5×"
            contentDescription = "Playback speed"
            setOnClickListener {
                speedIndex = (speedIndex + 1) % speeds.size
                val speed = speeds[speedIndex]
                mediaController?.setPlaybackSpeed(speed)
                text = "${speed}×"
            }
        }
        listOf(rewind, playPauseButton, forward, speedButton).forEachIndexed { index, it ->
            it.minimumWidth = 0
            it.setPadding(dp(4), 0, dp(4), 0)
            it.textSize = 14f
            it.setTextColor(Color.WHITE)
            it.backgroundTintList = ColorStateList.valueOf(
                if (index == 1) Color.rgb(67, 56, 202) else Color.rgb(51, 65, 85)
            )
            (it as MaterialButton).iconTint = ColorStateList.valueOf(Color.WHITE)
            it.iconGravity = MaterialButton.ICON_GRAVITY_TEXT_START
            it.iconPadding = dp(4)
            controls.addView(it, LinearLayout.LayoutParams(0, dp(52), 1f).apply {
                if (index > 0) marginStart = dp(4)
            })
        }
        panel.addView(playerTitle)
        panel.addView(seekBar)
        panel.addView(playerTime)
        panel.addView(controls)
        return panel
    }

    private fun showPodcasts() {
        currentPodcast = null
        showingAllEpisodes = false
        navigateBack.isEnabled = false
        backButton.visibility = View.GONE
        podcastHeader.visibility = View.GONE
        emptyState.visibility = View.GONE
        titleView.text = "Podcasts"
        recycler.adapter = podcastAdapter
        primaryButton.apply {
            visibility = View.VISIBLE
            contentDescription = getString(R.string.check_updates)
            tooltipText = getString(R.string.check_updates)
            setIconResource(R.drawable.ic_update)
            setOnClickListener { checkForUpdates() }
        }
        updateRefreshIndicator()
        addButton.visibility = View.VISIBLE
        recycler.setPadding(0, 0, 0, dp(88))
        secondaryButton.apply {
            visibility = View.VISIBLE
            text = ""
            contentDescription = "All episodes"
            setIconResource(R.drawable.ic_episodes)
            setOnClickListener { showAllEpisodes() }
        }
        lifecycleScope.launch {
            val podcasts = withContext(Dispatchers.IO) { app.database.podcasts() }
            if (recycler.adapter === podcastAdapter) {
                podcastAdapter.submit(podcasts)
                emptyState.visibility = if (podcasts.isEmpty()) View.VISIBLE else View.GONE
            }
        }
    }

    private fun showPodcast(podcast: Podcast) {
        currentPodcast = podcast
        showingAllEpisodes = false
        navigateBack.isEnabled = true
        backButton.visibility = View.VISIBLE
        podcastHeader.visibility = View.VISIBLE
        emptyState.visibility = View.GONE
        podcastArtwork.load(podcast.artworkUrl) {
            placeholder(R.drawable.ic_play)
            error(R.drawable.ic_play)
            crossfade(true)
        }
        podcastDescription.text = Html.fromHtml(podcast.description, Html.FROM_HTML_MODE_COMPACT).toString().trim()
        addButton.visibility = View.GONE
        recycler.setPadding(0, 0, 0, 0)
        titleView.text = podcast.title
        recycler.adapter = episodeAdapter
        primaryButton.apply {
            visibility = View.VISIBLE
            tooltipText = null
            text = ""
            contentDescription = "Refresh podcast"
            setIconResource(R.drawable.ic_refresh)
            setOnClickListener { refreshPodcast(podcast) }
        }
        updateRefreshIndicator()
        secondaryButton.apply {
            visibility = View.VISIBLE
            text = ""
            contentDescription = "Unsubscribe"
            setIconResource(R.drawable.ic_delete)
            setOnClickListener { confirmDeletePodcast(podcast) }
        }
        loadEpisodes()
    }

    private fun showAllEpisodes() {
        currentPodcast = null
        showingAllEpisodes = true
        navigateBack.isEnabled = true
        backButton.visibility = View.VISIBLE
        podcastHeader.visibility = View.GONE
        emptyState.visibility = View.GONE
        addButton.visibility = View.GONE
        recycler.setPadding(0, 0, 0, 0)
        titleView.text = "All Episodes"
        recycler.adapter = episodeAdapter
        primaryButton.apply {
            visibility = View.VISIBLE
            tooltipText = null
            text = ""
            contentDescription = "Refresh all podcasts"
            setIconResource(R.drawable.ic_refresh)
            setOnClickListener { refreshAll() }
        }
        updateRefreshIndicator()
        secondaryButton.visibility = View.GONE
        loadEpisodes()
    }

    private fun loadEpisodes() {
        val podcastId = currentPodcast?.id
        val allEpisodes = showingAllEpisodes
        val generation = ++episodeLoadGeneration
        lifecycleScope.launch {
            val episodes = withContext(Dispatchers.IO) {
                app.database.episodes(podcastId)
            }
            if (episodeLoadGeneration == generation &&
                currentPodcast?.id == podcastId && showingAllEpisodes == allEpisodes &&
                recycler.adapter === episodeAdapter
            ) {
                episodeAdapter.submit(episodes)
            }
        }
    }

    private fun showAddFeedDialog() {
        val input = EditText(this).apply {
            hint = "https://example.com/feed.xml"
            setSingleLine()
        }
        AlertDialog.Builder(this)
            .setTitle("Add podcast RSS feed")
            .setView(input)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Add") { _, _ ->
                val url = input.text.toString()
                runBusy(
                    message = "Adding podcast…",
                    work = { app.repository.subscribe(url) },
                    success = {
                        queueNewDownloads(it.newEpisodeIds)
                        showPodcasts()
                        toast("Subscribed to ${it.podcast.title}")
                    }
                )
            }
            .show()
    }

    private fun refreshPodcast(podcast: Podcast) {
        if (isRefreshing) return
        setRefreshing(true)
        runBusy(
            message = "Refreshing…",
            work = { app.repository.refresh(podcast.id) },
            success = {
                queueNewDownloads(it.newEpisodeIds)
                if (currentPodcast?.id == podcast.id) showPodcast(it.podcast)
                toast(if (it.newEpisodeIds.isEmpty()) "Feed is up to date" else "${it.newEpisodeIds.size} new episodes")
            },
            finished = { setRefreshing(false) }
        )
    }

    private fun refreshAll() {
        if (isRefreshing) return
        setRefreshing(true)
        lifecycleScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    app.database.podcasts().map { podcast ->
                        runCatching { app.repository.refresh(podcast.id) }
                    }
                }
                result.mapNotNull { it.getOrNull() }
                    .flatMap { it.newEpisodeIds }
                    .let(::queueNewDownloads)
                loadEpisodes()
                val failures = result.count { it.isFailure }
                toast(if (failures == 0) "All feeds refreshed" else "$failures feeds failed")
            } catch (error: Exception) {
                if (error is kotlinx.coroutines.CancellationException) throw error
                toast(error.message ?: "Refresh failed")
            } finally {
                setRefreshing(false)
            }
        }
    }

    private fun setRefreshing(refreshing: Boolean) {
        isRefreshing = refreshing
        updateRefreshIndicator()
    }

    private fun updateRefreshIndicator() {
        refreshAnimator?.cancel()
        refreshAnimator = null
        primaryButton.rotation = 0f
        val showRefresh = currentPodcast != null || showingAllEpisodes
        primaryButton.isEnabled = !isRefreshing || !showRefresh
        if (isRefreshing && showRefresh) {
            primaryButton.contentDescription = "Refreshing"
            refreshAnimator = ObjectAnimator.ofFloat(primaryButton, View.ROTATION, 0f, 360f).apply {
                duration = 900
                repeatCount = ValueAnimator.INFINITE
                interpolator = LinearInterpolator()
                start()
            }
        } else if (showRefresh) {
            primaryButton.contentDescription =
                if (showingAllEpisodes) "Refresh all podcasts" else "Refresh podcast"
        }
    }

    private fun confirmDeletePodcast(podcast: Podcast) {
        AlertDialog.Builder(this)
            .setTitle("Unsubscribe from ${podcast.title}?")
            .setMessage("Downloaded episodes for this podcast will also be removed.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Unsubscribe") { _, _ ->
                lifecycleScope.launch {
                    val files = withContext(Dispatchers.IO) { app.database.deletePodcast(podcast.id) }
                    files.forEach { File(it).delete() }
                    showPodcasts()
                }
            }
            .show()
    }

    private fun playEpisode(episode: Episode) {
        val generation = ++playRequestGeneration
        val controller = mediaController
        if (controller == null) {
            toast("Player is starting. Try again in a moment.")
            return
        }
        if (controller.currentMediaItem?.mediaId == episode.id) {
            if (controller.playbackState == Player.STATE_ENDED) {
                controller.seekTo(0)
                controller.prepare()
            }
            controller.play()
            renderPlayer()
            return
        }
        lifecycleScope.launch {
            val latest = withContext(Dispatchers.IO) { app.database.episode(episode.id) }
            if (generation != playRequestGeneration || mediaController !== controller) return@launch
            if (latest == null) {
                toast("Episode is no longer available")
                return@launch
            }
            val localFile = latest.localPath?.let(::File)?.takeIf { it.exists() }
            val uri = localFile?.let(Uri::fromFile) ?: Uri.parse(latest.audioUrl)
            val item = MediaItem.Builder()
                .setMediaId(latest.id)
                .setUri(uri)
                .setMediaMetadata(
                    MediaMetadata.Builder()
                        .setTitle(latest.title)
                        .setArtist(latest.podcastTitle)
                        .build()
                )
                .build()
            val resumePosition = latest.playbackPositionMs.takeIf {
                it > 0 && !latest.completed
            } ?: 0
            controller.setMediaItem(item, resumePosition)
            controller.setPlaybackSpeed(speeds[speedIndex])
            controller.prepare()
            controller.play()
            renderPlayer()
        }
    }

    private fun downloadEpisode(episode: Episode) {
        app.database.updateDownload(episode.id, DownloadState.QUEUED)
        val workId = EpisodeDownloadWorker.enqueue(this, episode.id)
        loadEpisodes()
        WorkManager.getInstance(this).getWorkInfoByIdLiveData(workId).observe(this) { info ->
            if (info?.state?.isFinished == true) {
                loadEpisodes()
                if (info.state == WorkInfo.State.SUCCEEDED) {
                    toast("Download complete")
                } else if (info.state == WorkInfo.State.FAILED) {
                    toast(info.outputData.getString(EpisodeDownloadWorker.KEY_ERROR) ?: "Download failed")
                }
            }
        }
    }

    private fun queueNewDownloads(episodeIds: List<String>) {
        episodeIds.take(3).forEach { episodeId ->
            val episode = app.database.episode(episodeId) ?: return@forEach
            if (episode.downloadState == DownloadState.NONE) downloadEpisode(episode)
        }
    }

    private fun deleteDownload(episode: Episode) {
        lifecycleScope.launch {
            val path = withContext(Dispatchers.IO) { app.database.deleteDownload(episode.id) }
            path?.let { File(it).delete() }
            loadEpisodes()
        }
    }

    private fun connectController() {
        val token = SessionToken(this, ComponentName(this, PodcastPlaybackService::class.java))
        controllerFuture = MediaController.Builder(this, token).buildAsync().also { future ->
            future.addListener({
                if (controllerFuture !== future) return@addListener
                runCatching { future.get() }
                    .onSuccess { controller ->
                        mediaController = controller
                        controller.addListener(object : Player.Listener {
                            override fun onEvents(player: Player, events: Player.Events) {
                                renderPlayer()
                                if (events.contains(Player.EVENT_PLAYBACK_STATE_CHANGED)) loadEpisodes()
                            }
                        })
                        renderPlayer()
                    }
                    .onFailure { toast("Unable to start player: ${it.message}") }
            }, ContextCompat.getMainExecutor(this))
        }
    }

    private fun renderPlayer() {
        val controller = mediaController
        val item = controller?.currentMediaItem
        if (controller == null || item == null) {
            playerPanel.visibility = View.GONE
            episodeAdapter.updatePlayback(null)
            return
        }
        episodeAdapter.updatePlayback(LivePlayback(
            item.mediaId, controller.currentPosition, controller.duration,
            controller.isPlaying, controller.playbackState == Player.STATE_ENDED
        ))
        playerPanel.visibility = View.VISIBLE
        playerTitle.text = item.mediaMetadata.title ?: "Now playing"
        playPauseButton.setIconResource(if (controller.isPlaying) R.drawable.ic_pause else R.drawable.ic_play)
        playPauseButton.contentDescription = if (controller.isPlaying) "Pause" else "Play"
        speedButton.text = "${controller.playbackParameters.speed}×"
        playerTime.text = "${formatTime(controller.currentPosition)} / ${formatTime(controller.duration)}"
        if (!userSeeking && controller.duration > 0) {
            seekBar.progress = ((controller.currentPosition * seekBar.max) / controller.duration)
                .toInt().coerceIn(0, seekBar.max)
        } else if (!userSeeking) {
            seekBar.progress = 0
        }
    }

    private fun formatTime(milliseconds: Long): String {
        if (milliseconds < 0) return "--:--"
        val seconds = milliseconds / 1000
        return if (seconds >= 3600) {
            "%d:%02d:%02d".format(seconds / 3600, seconds / 60 % 60, seconds % 60)
        } else {
            "%d:%02d".format(seconds / 60, seconds % 60)
        }
    }

    private fun <T> runBusy(
        message: String,
        work: () -> T,
        success: (T) -> Unit,
        finished: () -> Unit = {},
    ) {
        lifecycleScope.launch {
            primaryButton.isEnabled = false
            addButton.isEnabled = false
            toast(message)
            runCatching { withContext(Dispatchers.IO) { work() } }
                .onSuccess(success)
                .onFailure { toast(it.message ?: "Operation failed") }
            primaryButton.isEnabled = true
            addButton.isEnabled = true
            finished()
        }
    }

    private fun checkForUpdates() {
        runBusy(
            message = "Checking for updates…",
            work = { UpdateChecker.latestVersion() },
            success = { version ->
                if (UpdateChecker.isNewerVersion(version, BuildConfig.VERSION_NAME)) {
                    AlertDialog.Builder(this)
                        .setTitle("Update available")
                        .setMessage("Version $version is available. Open the release page to download the APK and install it over this app.")
                        .setNegativeButton("Later", null)
                        .setPositiveButton("Open release") { _, _ ->
                            val url = "https://github.com/richorama/pwa-podcaster/releases/tag/android-v$version"
                            runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
                                .onFailure { toast("Unable to open release page") }
                        }
                        .show()
                } else {
                    toast("You're running the latest version")
                }
            }
        )
    }

    private fun requestNotificationPermission() {
        if (
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    private fun showCrashReport() {
        val report = CrashReport.read(this) ?: return
        AlertDialog.Builder(this)
            .setTitle("Podcaster stopped unexpectedly")
            .setMessage("A crash report is saved on this device. Copy and share it to help diagnose the problem. It may contain private information, so review it before sharing.")
            .setPositiveButton("Copy report") { _, _ ->
                val clipboard = getSystemService(ClipboardManager::class.java)
                clipboard.setPrimaryClip(ClipData.newPlainText("Podcaster crash report", report))
                toast("Crash report copied")
            }
            .setNegativeButton("Delete report") { _, _ -> CrashReport.clear(this) }
            .setNeutralButton("Later", null)
            .show()
    }
}
