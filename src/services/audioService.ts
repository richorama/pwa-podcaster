import { db, type Episode } from "./db";

let audio: HTMLAudioElement | null = null;
let currentEpisodeId: string | null = null;
let saveInterval: ReturnType<typeof setInterval> | null = null;
let objectUrl: string | null = null;
let playbackRate = 1.5;
let pendingSeekPosition: number | null = null;

type PlayerCallback = () => void;
const listeners = new Set<PlayerCallback>();
let playbackErrorHandler: ((message: string) => void) | null = null;

export function subscribe(cb: PlayerCallback) {
  listeners.add(cb);
  return () => listeners.delete(cb);
}

function notify() {
  listeners.forEach((cb) => cb());
}

export function getAudio(): HTMLAudioElement | null {
  return audio;
}

export function getCurrentEpisodeId(): string | null {
  return currentEpisodeId;
}

export function setPlaybackErrorHandler(
  handler: ((message: string) => void) | null
) {
  playbackErrorHandler = handler;
}

export async function play(episodeId: string) {
  const episode = await db.episodes.get(episodeId);
  if (!episode) throw new Error("Episode not found");

  // If same episode, just resume
  if (currentEpisodeId === episodeId && audio) {
    await audio.play();
    notify();
    return;
  }

  // Cleanup previous
  stop();

  // Create audio source
  let src: string;
  if (episode.downloaded && episode.localBlob) {
    objectUrl = URL.createObjectURL(episode.localBlob);
    src = objectUrl;
  } else {
    src = episode.audioUrl;
  }

  audio = new Audio(src);
  audio.preload = "auto";
  audio.setAttribute("playsinline", "");
  audio.style.display = "none";
  audio.playbackRate = playbackRate;
  document.body.appendChild(audio);
  currentEpisodeId = episodeId;

  pendingSeekPosition =
    episode.playbackPosition > 30 && !episode.completed
      ? episode.playbackPosition
      : null;

  audio.addEventListener("timeupdate", handleTimeUpdate);
  audio.addEventListener("ended", handleEnded);
  audio.addEventListener("play", notify);
  audio.addEventListener("pause", notify);
  audio.addEventListener("loadedmetadata", handleLoadedMetadata);
  audio.addEventListener("durationchange", updateMediaSessionPosition);
  audio.addEventListener("timeupdate", updateMediaSessionPosition);
  audio.addEventListener("error", handlePlaybackError);

  try {
    await audio.play();
  } catch (error) {
    cleanupAudio(false);
    throw new Error(getPlaybackErrorMessage(error));
  }

  // Save position every 5 seconds
  saveInterval = setInterval(() => savePosition(), 5000);

  // Set Media Session
  updateMediaSession(episode);
  notify();
}

export function pause() {
  audio?.pause();
  void savePosition();
  notify();
}

export function togglePlayPause() {
  if (!audio) return;
  if (audio.paused) {
    resumePlayback();
  } else {
    audio.pause();
  }
  notify();
}

export function seek(time: number) {
  if (!audio) return;
  audio.currentTime = Math.max(0, Math.min(time, audio.duration || 0));
  notify();
}

export function skip(seconds: number) {
  if (!audio) return;
  audio.currentTime = Math.max(
    0,
    Math.min(audio.currentTime + seconds, audio.duration || 0)
  );
  notify();
}

export function setSpeed(rate: number) {
  playbackRate = rate;
  if (audio) audio.playbackRate = rate;
  notify();
}

export function stop() {
  cleanupAudio(true);
}

function cleanupAudio(save: boolean) {
  if (saveInterval) clearInterval(saveInterval);
  saveInterval = null;
  if (save) void savePosition();

  if (audio) {
    audio.pause();
    audio.removeEventListener("timeupdate", handleTimeUpdate);
    audio.removeEventListener("ended", handleEnded);
    audio.removeEventListener("play", notify);
    audio.removeEventListener("pause", notify);
    audio.removeEventListener("loadedmetadata", handleLoadedMetadata);
    audio.removeEventListener("durationchange", updateMediaSessionPosition);
    audio.removeEventListener("timeupdate", updateMediaSessionPosition);
    audio.removeEventListener("error", handlePlaybackError);
    audio.src = "";
    audio.remove();
    audio = null;
  }

  if (objectUrl) {
    URL.revokeObjectURL(objectUrl);
    objectUrl = null;
  }

  currentEpisodeId = null;
  pendingSeekPosition = null;
  notify();
}

function handleTimeUpdate() {
  // Notify UI for progress updates
  notify();
}

function handleLoadedMetadata() {
  if (audio && pendingSeekPosition !== null) {
    const position = Number.isFinite(audio.duration) && audio.duration > 0
      ? Math.min(pendingSeekPosition, audio.duration)
      : pendingSeekPosition;
    try {
      audio.currentTime = position;
    } catch {
      // Some streams do not become seekable immediately after metadata loads.
    }
    pendingSeekPosition = null;
  }
  notify();
  updateMediaSessionPosition();
}

async function handleEnded() {
  if (!currentEpisodeId) return;
  await db.episodes.update(currentEpisodeId, {
    completed: true,
    playbackPosition: 0,
    lastPlayed: Date.now(),
  });
  notify();
}

function handlePlaybackError() {
  const message = getPlaybackErrorMessage();
  if ((audio?.currentTime ?? 0) > 0) void savePosition();
  playbackErrorHandler?.(message);
  notify();
}

function resumePlayback() {
  void audio?.play().catch((error) => {
    playbackErrorHandler?.(getPlaybackErrorMessage(error));
    notify();
  });
}

function getPlaybackErrorMessage(error?: unknown): string {
  if (error instanceof Error && error.message) return `Playback failed: ${error.message}`;

  switch (audio?.error?.code) {
    case 1:
      return "Playback was interrupted";
    case 2:
      return "Playback stopped because of a network error";
    case 3:
      return "This episode could not be decoded";
    case 4:
      return "This episode's audio format is not supported";
    default:
      return "Playback failed";
  }
}

async function savePosition() {
  if (!audio || !currentEpisodeId) return;
  const position = audio.currentTime;
  const duration = audio.duration || 0;
  const completed = duration > 0 && position / duration >= 0.95;

  await db.episodes.update(currentEpisodeId, {
    playbackPosition: position,
    completed,
    lastPlayed: Date.now(),
  });
}

function updateMediaSession(episode: Episode) {
  if (!("mediaSession" in navigator)) return;

  try {
    navigator.mediaSession.metadata = new MediaMetadata({
      title: episode.title,
      artist: "Podcast",
      artwork: [],
    });
  } catch {
    // Playback remains usable on browsers with partial Media Session support.
  }

  setMediaSessionAction("play", () => {
    resumePlayback();
  });
  setMediaSessionAction("pause", () => {
    audio?.pause();
    notify();
  });
  setMediaSessionAction("seekbackward", () => skip(-30));
  setMediaSessionAction("seekforward", () => skip(30));
}

function setMediaSessionAction(
  action: MediaSessionAction,
  handler: MediaSessionActionHandler
) {
  try {
    navigator.mediaSession.setActionHandler(action, handler);
  } catch {
    // Individual actions are optional across browser implementations.
  }
}

function updateMediaSessionPosition() {
  if (!audio || !("mediaSession" in navigator)) return;
  const duration = audio.duration;
  if (!Number.isFinite(duration) || duration <= 0) return;

  try {
    navigator.mediaSession.playbackState = audio.paused ? "paused" : "playing";
    navigator.mediaSession.setPositionState({
      duration,
      playbackRate: audio.playbackRate,
      position: Math.min(audio.currentTime, duration),
    });
  } catch {
    // Position state is an enhancement and must not interrupt playback.
  }
}

function saveForPageLifecycle() {
  void savePosition();
}

window.addEventListener("pagehide", saveForPageLifecycle);
document.addEventListener("visibilitychange", () => {
  if (document.visibilityState === "hidden") saveForPageLifecycle();
});
