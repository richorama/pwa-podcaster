package com.richorama.podcaster

import android.Manifest
import android.content.ComponentName
import android.content.ClipData
import android.content.ClipboardManager
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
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
import com.google.common.util.concurrent.ListenableFuture
import com.google.android.material.button.MaterialButton
import com.richorama.podcaster.download.EpisodeDownloadWorker
import com.richorama.podcaster.model.DownloadState
import com.richorama.podcaster.model.Episode
import com.richorama.podcaster.model.Podcast
import com.richorama.podcaster.playback.PodcastPlaybackService
import com.richorama.podcaster.ui.EpisodeAdapter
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
    private lateinit var recycler: RecyclerView
    private lateinit var playerPanel: LinearLayout
    private lateinit var playerTitle: TextView
    private lateinit var seekBar: SeekBar
    private lateinit var playPauseButton: Button
    private lateinit var speedButton: Button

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
        handler.post(updatePlayer)
    }

    override fun onStop() {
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
            iconGravity = MaterialButton.ICON_GRAVITY_TEXT_START
            contentDescription = "Back"
            minimumWidth = dp(48)
            setPadding(dp(12), 0, dp(12), 0)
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
        listOf(primaryButton, secondaryButton).forEach {
            it.minimumWidth = dp(48)
            it.setPadding(dp(12), 0, dp(12), 0)
            it.iconGravity = MaterialButton.ICON_GRAVITY_TEXT_START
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
        toolbar.addView(backButton)
        toolbar.addView(
            titleColumn,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )
        toolbar.addView(secondaryButton)
        toolbar.addView(primaryButton)

        recycler = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@MainActivity)
            setBackgroundColor(Color.rgb(15, 23, 42))
        }
        playerPanel = createPlayerPanel()
        root.addView(toolbar)
        root.addView(
            recycler,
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
        val controls = LinearLayout(this).apply { gravity = Gravity.CENTER }
        val rewind = MaterialButton(this).apply {
            text = "−30"
            setOnClickListener {
                mediaController?.let { it.seekTo((it.currentPosition - 30_000).coerceAtLeast(0)) }
            }
        }
        playPauseButton = MaterialButton(this).apply {
            text = "Play"
            setOnClickListener {
                mediaController?.let { if (it.isPlaying) it.pause() else it.play() }
            }
        }
        val forward = MaterialButton(this).apply {
            text = "+30"
            setOnClickListener {
                mediaController?.let {
                    val duration = it.duration.takeIf { value -> value > 0 } ?: Long.MAX_VALUE
                    it.seekTo((it.currentPosition + 30_000).coerceAtMost(duration))
                }
            }
        }
        speedButton = MaterialButton(this).apply {
            text = "1.5×"
            setOnClickListener {
                speedIndex = (speedIndex + 1) % speeds.size
                val speed = speeds[speedIndex]
                mediaController?.setPlaybackSpeed(speed)
                text = "${speed}×"
            }
        }
        listOf(rewind, playPauseButton, forward, speedButton).forEach {
            it.minimumWidth = 0
            it.setPadding(0, 0, 0, 0)
            it.textSize = 12f
            controls.addView(it, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        panel.addView(playerTitle)
        panel.addView(seekBar)
        panel.addView(controls)
        return panel
    }

    private fun showPodcasts() {
        currentPodcast = null
        showingAllEpisodes = false
        navigateBack.isEnabled = false
        backButton.visibility = View.GONE
        titleView.text = "Podcasts"
        recycler.adapter = podcastAdapter
        primaryButton.apply {
            text = ""
            contentDescription = "Add podcast"
            setIconResource(R.drawable.ic_add)
            setOnClickListener { showAddFeedDialog() }
        }
        secondaryButton.apply {
            visibility = View.VISIBLE
            text = ""
            contentDescription = "All episodes"
            setIconResource(R.drawable.ic_episodes)
            setOnClickListener { showAllEpisodes() }
        }
        lifecycleScope.launch {
            podcastAdapter.submit(withContext(Dispatchers.IO) { app.database.podcasts() })
        }
    }

    private fun showPodcast(podcast: Podcast) {
        currentPodcast = podcast
        showingAllEpisodes = false
        navigateBack.isEnabled = true
        backButton.visibility = View.VISIBLE
        titleView.text = podcast.title
        recycler.adapter = episodeAdapter
        primaryButton.apply {
            text = ""
            contentDescription = "Refresh podcast"
            setIconResource(R.drawable.ic_refresh)
            setOnClickListener { refreshPodcast(podcast) }
        }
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
        titleView.text = "All Episodes"
        recycler.adapter = episodeAdapter
        primaryButton.apply {
            text = ""
            contentDescription = "Refresh all podcasts"
            setIconResource(R.drawable.ic_refresh)
            setOnClickListener { refreshAll() }
        }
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
        runBusy(
            message = "Refreshing…",
            work = { app.repository.refresh(podcast.id) },
            success = {
                queueNewDownloads(it.newEpisodeIds)
                currentPodcast = it.podcast
                showPodcast(it.podcast)
                toast(if (it.newEpisodeIds.isEmpty()) "Feed is up to date" else "${it.newEpisodeIds.size} new episodes")
            }
        )
    }

    private fun refreshAll() {
        lifecycleScope.launch {
            primaryButton.isEnabled = false
            val result = withContext(Dispatchers.IO) {
                app.database.podcasts().map { podcast ->
                    runCatching { app.repository.refresh(podcast.id) }
                }
            }
            result.mapNotNull { it.getOrNull() }
                .flatMap { it.newEpisodeIds }
                .let(::queueNewDownloads)
            primaryButton.isEnabled = true
            loadEpisodes()
            val failures = result.count { it.isFailure }
            toast(if (failures == 0) "All feeds refreshed" else "$failures feeds failed")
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
        val controller = mediaController
        if (controller == null) {
            toast("Player is starting. Try again in a moment.")
            return
        }
        val localFile = episode.localPath?.let(::File)?.takeIf { it.exists() }
        val uri = localFile?.let(Uri::fromFile) ?: Uri.parse(episode.audioUrl)
        val item = MediaItem.Builder()
            .setMediaId(episode.id)
            .setUri(uri)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(episode.title)
                    .setArtist(episode.podcastTitle)
                    .build()
            )
            .build()
        val resumePosition = episode.playbackPositionMs.takeIf {
            it > 30_000 && !episode.completed
        } ?: 0
        controller.setMediaItem(item, resumePosition)
        controller.setPlaybackSpeed(speeds[speedIndex])
        controller.prepare()
        controller.play()
        renderPlayer()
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
            return
        }
        playerPanel.visibility = View.VISIBLE
        playerTitle.text = item.mediaMetadata.title ?: "Now playing"
        playPauseButton.text = if (controller.isPlaying) "Pause" else "Play"
        speedButton.text = "${controller.playbackParameters.speed}×"
        if (!userSeeking && controller.duration > 0) {
            seekBar.progress = ((controller.currentPosition * seekBar.max) / controller.duration)
                .toInt().coerceIn(0, seekBar.max)
        }
    }

    private fun <T> runBusy(
        message: String,
        work: () -> T,
        success: (T) -> Unit,
    ) {
        lifecycleScope.launch {
            primaryButton.isEnabled = false
            toast(message)
            runCatching { withContext(Dispatchers.IO) { work() } }
                .onSuccess(success)
                .onFailure { toast(it.message ?: "Operation failed") }
            primaryButton.isEnabled = true
        }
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
