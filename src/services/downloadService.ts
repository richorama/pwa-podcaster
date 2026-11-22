import { db } from "./db";

export const AUDIO_CACHE_NAME = "podcast-audio-v1";

interface DownloadMessageResult {
  type: "DOWNLOAD_AUDIO_RESULT";
  episodeId: string;
  ok: boolean;
  error?: string;
}

const inFlightDownloads = new Map<string, Promise<void>>();
let downloadQueue = Promise.resolve();
const DOWNLOAD_RESPONSE_TIMEOUT_MS = 30 * 60 * 1000;

export async function downloadEpisode(
  episodeId: string,
  onProgress?: (loaded: number, total: number) => void
): Promise<void> {
  const existingDownload = inFlightDownloads.get(episodeId);
  if (existingDownload) return existingDownload;

  const download = downloadQueue.then(() =>
    performDownload(episodeId, onProgress)
  );
  downloadQueue = download.catch(() => undefined);
  inFlightDownloads.set(episodeId, download);

  try {
    await download;
  } finally {
    inFlightDownloads.delete(episodeId);
  }
}

async function performDownload(
  episodeId: string,
  onProgress?: (loaded: number, total: number) => void
): Promise<void> {
  const episode = await db.episodes.get(episodeId);
  if (!episode) throw new Error("Episode not found");
  if (episode.downloaded) return;

  await db.episodes.update(episodeId, { downloadPending: true });

  try {
    const worker = await getDownloadWorker();
    if (worker) {
      onProgress?.(0, 0);
      await requestServiceWorkerDownload(worker, episodeId, episode.audioUrl);
      await db.episodes.update(episodeId, {
        downloaded: true,
        downloadPending: false,
        localBlob: undefined,
      });
      return;
    }

    await downloadToIndexedDb(episodeId, episode.audioUrl, onProgress);
  } catch (error) {
    await db.episodes.update(episodeId, {
      downloadPending: shouldRetryDownload(error),
    });
    throw error;
  }
}

function requestServiceWorkerDownload(
  worker: ServiceWorker,
  episodeId: string,
  audioUrl: string
): Promise<void> {
  return new Promise((resolve, reject) => {
    const channel = new MessageChannel();
    const timeout = setTimeout(() => {
      channel.port1.close();
      reject(new Error("Download timed out. It will retry later."));
    }, DOWNLOAD_RESPONSE_TIMEOUT_MS);

    channel.port1.onmessage = (event: MessageEvent<DownloadMessageResult>) => {
      clearTimeout(timeout);
      channel.port1.close();
      if (event.data.ok) {
        resolve();
      } else {
        reject(new Error(event.data.error || "Download failed"));
      }
    };
    try {
      worker.postMessage(
        { type: "DOWNLOAD_AUDIO", episodeId, audioUrl },
        [channel.port2]
      );
    } catch (error) {
      clearTimeout(timeout);
      channel.port1.close();
      reject(error);
    }
  });
}

function shouldRetryDownload(error: unknown): boolean {
  const message = error instanceof Error ? error.message : String(error);
  const status = message.match(/HTTP\s+(\d{3})|failed:\s*(\d{3})/i);
  if (!status) return true;

  const code = Number(status[1] || status[2]);
  return code === 408 || code === 429 || code >= 500;
}

async function getDownloadWorker(): Promise<ServiceWorker | null> {
  if (!("serviceWorker" in navigator)) return null;
  if (navigator.serviceWorker.controller) {
    return navigator.serviceWorker.controller;
  }

  const registration = await navigator.serviceWorker.getRegistration();
  return registration?.active || registration?.waiting || null;
}

async function downloadToIndexedDb(
  episodeId: string,
  audioUrl: string,
  onProgress?: (loaded: number, total: number) => void
): Promise<void> {
  const response = await fetch(audioUrl);
  if (!response.ok) throw new Error(`Download failed: ${response.status}`);

  const contentLength = Number(response.headers.get("content-length")) || 0;
  const reader = response.body?.getReader();

  if (!reader) {
    // Fallback: just get the whole blob at once
    const blob = await response.blob();
    await db.episodes.update(episodeId, {
      downloaded: true,
      downloadPending: false,
      localBlob: blob,
    });
    return;
  }

  const chunks: Uint8Array[] = [];
  let loaded = 0;

  while (true) {
    const { done, value } = await reader.read();
    if (done) break;
    chunks.push(value);
    loaded += value.length;
    onProgress?.(loaded, contentLength);
  }

  const contentType = response.headers.get("content-type") || "audio/mpeg";
  const blob = new Blob(chunks as BlobPart[], { type: contentType });

  try {
    await db.episodes.update(episodeId, {
      downloaded: true,
      downloadPending: false,
      localBlob: blob,
    });
  } catch (err: any) {
    if (err.name === "QuotaExceededError") {
      throw new Error("Storage quota exceeded. Please delete some downloads.");
    }
    throw err;
  }
}

export async function deleteDownload(episodeId: string): Promise<void> {
  const episode = await db.episodes.get(episodeId);
  if (episode) {
    await removeCachedAudio(episode.audioUrl);
  }

  await db.episodes.update(episodeId, {
    downloaded: false,
    downloadPending: false,
    localBlob: undefined,
  });
}

export async function resumePendingDownloads(): Promise<void> {
  await reconcileDownloads();
  const episodes = await db.episodes.toArray();
  const pending = episodes.filter((episode) => episode.downloadPending);
  await Promise.allSettled(pending.map((episode) => downloadEpisode(episode.id)));
}

export async function reconcileDownloads(): Promise<void> {
  const episodes = await db.episodes.toArray();
  const storedDownloads = episodes.filter(
    (episode) => (episode.downloaded || episode.downloadPending) && !episode.localBlob
  );
  if (storedDownloads.length === 0 || !("caches" in window)) return;

  let cache: Cache;
  try {
    cache = await caches.open(AUDIO_CACHE_NAME);
  } catch (error) {
    console.warn("Unable to inspect downloaded audio cache", error);
    return;
  }

  await Promise.all(storedDownloads.map(async (episode) => {
    let cached: Response | undefined;
    try {
      cached = await cache.match(episode.audioUrl);
    } catch (error) {
      console.warn("Unable to inspect cached episode", episode.audioUrl, error);
      return;
    }

    if (cached) {
      if (!episode.downloaded || episode.downloadPending) {
        await db.episodes.update(episode.id, {
          downloaded: true,
          downloadPending: false,
        });
      }
    } else if (episode.downloaded) {
      await db.episodes.update(episode.id, {
        downloaded: false,
        downloadPending: episode.downloadPending ?? false,
      });
    }
  }));
}

export async function removeCachedAudio(audioUrl: string): Promise<void> {
  if (!("caches" in window)) return;
  try {
    const cache = await caches.open(AUDIO_CACHE_NAME);
    await cache.delete(audioUrl);
  } catch (error) {
    console.warn("Unable to remove cached audio", error);
  }
}

/**
 * Auto-cleanup: remove downloaded blobs from played episodes,
 * and delete old played episodes entirely.
 * Returns counts for toast reporting.
 */
export async function cleanupEpisodes(
  currentEpisodeId: string | null
): Promise<{ blobsRemoved: number; episodesDeleted: number }> {
  let blobsRemoved = 0;
  let episodesDeleted = 0;

  const thirtyDaysAgo = Date.now() - 30 * 24 * 60 * 60 * 1000;

  // Get all completed episodes
  const played = await db.episodes
    .where("completed")
    .equals(1)
    .toArray();

  for (const ep of played) {
    // Never touch the currently-playing episode
    if (ep.id === currentEpisodeId) continue;

    // Delete old played episodes entirely (>30 days since published)
    if (ep.pubDate > 0 && ep.pubDate < thirtyDaysAgo) {
      await removeCachedAudio(ep.audioUrl);
      await db.episodes.delete(ep.id);
      episodesDeleted++;
      continue;
    }

    // Remove blobs from played episodes to free storage
    if (ep.downloaded) {
      await removeCachedAudio(ep.audioUrl);
      await db.episodes.update(ep.id, {
        downloaded: false,
        downloadPending: false,
        localBlob: undefined,
      });
      blobsRemoved++;
    }
  }

  return { blobsRemoved, episodesDeleted };
}

export async function getAudioUrl(episodeId: string): Promise<string> {
  const episode = await db.episodes.get(episodeId);
  if (!episode) throw new Error("Episode not found");

  if (episode.downloaded && episode.localBlob) {
    return URL.createObjectURL(episode.localBlob);
  }

  return episode.audioUrl;
}
