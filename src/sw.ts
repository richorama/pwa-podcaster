/// <reference lib="webworker" />

import { cleanupOutdatedCaches, precacheAndRoute } from "workbox-precaching";

declare const self: ServiceWorkerGlobalScope & {
  __WB_MANIFEST: Array<{
    url: string;
    revision?: string | null;
  }>;
};

const AUDIO_CACHE_NAME = "podcast-audio-v1";

precacheAndRoute(self.__WB_MANIFEST);
cleanupOutdatedCaches();
self.skipWaiting();

self.addEventListener("activate", (event) => {
  event.waitUntil(self.clients.claim());
});

self.addEventListener("fetch", (event) => {
  if (!isAudioRequest(event.request)) return;
  event.respondWith(getCachedAudio(event.request));
});

self.addEventListener("message", (event) => {
  const message = event.data;
  if (message?.type === "DOWNLOAD_AUDIO") {
    event.waitUntil(
      cacheAudio(message.audioUrl)
        .then(() => {
          event.ports[0]?.postMessage({
            type: "DOWNLOAD_AUDIO_RESULT",
            episodeId: message.episodeId,
            ok: true,
          });
        })
        .catch((error: unknown) => {
          event.ports[0]?.postMessage({
            type: "DOWNLOAD_AUDIO_RESULT",
            episodeId: message.episodeId,
            ok: false,
            error: error instanceof Error ? error.message : "Download failed",
          });
        })
    );
  }

  if (message?.type === "DELETE_AUDIO") {
    event.waitUntil(
      caches.open(AUDIO_CACHE_NAME)
        .then((cache) => cache.delete(message.audioUrl))
    );
  }
});

function isAudioRequest(request: Request): boolean {
  if (request.destination === "audio") return true;
  return /\.(mp3|m4a|mp4|aac|ogg|opus|wav)(?:$|[?#])/i.test(request.url);
}

async function getCachedAudio(request: Request): Promise<Response> {
  const cache = await caches.open(AUDIO_CACHE_NAME);
  const cached = await cache.match(request.url);
  if (cached && !request.headers.has("range")) return cached;

  if (cached) {
    try {
      return await fetch(request);
    } catch {
      return cached;
    }
  }

  return fetch(request);
}

async function cacheAudio(audioUrl: string): Promise<void> {
  const cache = await caches.open(AUDIO_CACHE_NAME);
  if (await cache.match(audioUrl)) return;

  const response = await fetch(audioUrl, {
    mode: "no-cors",
    credentials: "omit",
    cache: "no-store",
  });
  if (!response.ok && response.type !== "opaque") {
    throw new Error(`Download failed: HTTP ${response.status}`);
  }

  await cache.put(audioUrl, response);
}
