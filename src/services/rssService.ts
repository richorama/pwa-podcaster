import { XMLParser } from "fast-xml-parser";
import { db, type Episode, type Podcast } from "./db";
import { removeCachedAudio } from "./downloadService";

const parser = new XMLParser({
  ignoreAttributes: false,
  attributeNamePrefix: "@_",
});

const FETCH_TIMEOUT_MS = 10_000;

// CORS proxies to try, in order. The first successful one wins.
const CORS_PROXIES = [
  (url: string) => `https://api.allorigins.win/raw?url=${encodeURIComponent(url)}`,
  (url: string) => `https://corsproxy.io/?url=${encodeURIComponent(url)}`,
  (url: string) => `https://api.codetabs.com/v1/proxy?quest=${encodeURIComponent(url)}`,
];

interface Rss2JsonItem {
  title?: string;
  pubDate?: string;
  guid?: string;
  link?: string;
  description?: string;
  content?: string;
  thumbnail?: string;
  enclosure?: {
    link?: string;
    duration?: number | string;
  };
}

interface Rss2JsonResponse {
  status?: string;
  message?: string;
  feed?: {
    title?: string;
    description?: string;
    image?: string;
  };
  items?: Rss2JsonItem[];
}

function normalizeFeedUrl(rawUrl: string): string {
  let url: URL;
  try {
    url = new URL(rawUrl.trim());
  } catch {
    throw new Error("Enter a valid RSS feed URL");
  }

  if (url.protocol !== "http:" && url.protocol !== "https:") {
    throw new Error("RSS feed URL must use HTTP or HTTPS");
  }

  return url.href;
}

async function fetchWithTimeout(url: string): Promise<Response> {
  const controller = new AbortController();
  const timeout = setTimeout(() => controller.abort(), FETCH_TIMEOUT_MS);
  try {
    return await fetch(url, { signal: controller.signal });
  } finally {
    clearTimeout(timeout);
  }
}

async function corsFetch(url: string): Promise<Response> {
  const errors: string[] = [];

  // First try direct fetch (works if the server allows CORS, or in contexts
  // where CORS is not enforced, e.g. some browser extensions)
  try {
    const direct = await fetchWithTimeout(url);
    if (direct.ok) return direct;
    errors.push(`direct: HTTP ${direct.status}`);
  } catch (err) {
    errors.push(`direct: ${getErrorMessage(err)}`);
  }

  const attempts = CORS_PROXIES.map(async (makeProxy) => {
    try {
      const res = await fetchWithTimeout(makeProxy(url));
      if (res.ok) return res;
      throw new Error(`HTTP ${res.status}`);
    } catch (err) {
      errors.push(getErrorMessage(err));
      throw err;
    }
  });

  return new Promise<Response>((resolve, reject) => {
    let failures = 0;
    for (const attempt of attempts) {
      attempt.then(resolve).catch(() => {
        failures++;
        if (failures === attempts.length) {
          reject(new Error(
            `Unable to fetch this RSS feed directly or through a CORS proxy. ${errors.join("; ")}`
          ));
        }
      });
    }
  });
}

function getErrorMessage(error: unknown): string {
  return error instanceof Error ? error.message : "network error";
}

export function hashString(str: string): string {
  let hash = 0;
  for (let i = 0; i < str.length; i++) {
    const char = str.charCodeAt(i);
    hash = (hash << 5) - hash + char;
    hash |= 0;
  }
  return Math.abs(hash).toString(36);
}

export function parseDuration(raw: string | number | undefined): number {
  if (!raw) return 0;
  if (typeof raw === "number") return Number.isFinite(raw) && raw >= 0 ? raw : 0;
  const parts = raw.split(":").map(Number);
  if (parts.some((part) => !Number.isFinite(part) || part < 0)) return 0;
  if (parts.length === 3) return parts[0] * 3600 + parts[1] * 60 + parts[2];
  if (parts.length === 2) return parts[0] * 60 + parts[1];
  const seconds = Number.parseInt(raw, 10);
  return Number.isFinite(seconds) && seconds >= 0 ? seconds : 0;
}

function makeEpisodeId(podcastId: string, guid: unknown): string {
  void podcastId;
  return hashString(String(guid));
}

function parseXmlFeed(xml: string, rssUrl: string): {
  podcast: Podcast;
  episodes: Episode[];
} {
  const result = parser.parse(xml);
  const channel = result?.rss?.channel;
  if (!channel) throw new Error("Invalid RSS feed: no channel found");

  const podcastId = hashString(rssUrl);
  const artwork =
    channel["itunes:image"]?.["@_href"] ||
    channel.image?.url ||
    "";

  const podcast: Podcast = {
    id: podcastId,
    title: channel.title || "Untitled Podcast",
    artwork,
    description: channel.description || "",
    rssUrl,
    lastChecked: Date.now(),
  };

  const items = Array.isArray(channel.item)
    ? channel.item
    : channel.item
      ? [channel.item]
      : [];

  const episodes = items.flatMap((item: any): Episode[] => {
    const enclosure = item.enclosure || {};
    const audioUrl = enclosure["@_url"] || "";
    if (!audioUrl) return [];

    const guid =
      item.guid?.["#text"] || item.guid || audioUrl || item.title;

    return [{
      id: makeEpisodeId(podcastId, guid),
      podcastId,
      title: item.title || "Untitled Episode",
      description: item["itunes:summary"] || item.description || "",
      audioUrl,
      pubDate: item.pubDate ? Date.parse(item.pubDate) || 0 : 0,
      duration: parseDuration(item["itunes:duration"]),
      downloaded: false,
      playbackPosition: 0,
      completed: false,
    }];
  });

  return { podcast, episodes };
}

async function fetchViaRss2Json(rssUrl: string): Promise<{
  podcast: Podcast;
  episodes: Episode[];
}> {
  const requestUrl = new URL(rssUrl);
  // The converter caches by feed URL, independently of browser caching.
  requestUrl.searchParams.set("_podcaster_refresh", String(Date.now()));
  const endpoint =
    `https://api.rss2json.com/v1/api.json?count=100&rss_url=${encodeURIComponent(requestUrl.href)}`;
  const response = await fetchWithTimeout(endpoint);
  if (!response.ok) {
    throw new Error(`RSS fallback failed: HTTP ${response.status}`);
  }

  const result = await response.json() as Rss2JsonResponse;
  if (result.status !== "ok" || !result.feed) {
    throw new Error(result.message || "RSS fallback returned an invalid feed");
  }

  const podcastId = hashString(rssUrl);
  const podcast: Podcast = {
    id: podcastId,
    title: result.feed.title || "Untitled Podcast",
    artwork: result.feed.image || "",
    description: result.feed.description || "",
    rssUrl,
    lastChecked: Date.now(),
  };

  const episodes = (result.items || []).flatMap((item): Episode[] => {
    const audioUrl = item.enclosure?.link || "";
    if (!audioUrl) return [];

    return [{
      id: makeEpisodeId(podcastId, item.guid || audioUrl || item.title),
      podcastId,
      title: item.title || "Untitled Episode",
      description: item.description || item.content || "",
      audioUrl,
      pubDate: item.pubDate ? Date.parse(item.pubDate) || 0 : 0,
      duration: parseDuration(item.enclosure?.duration),
      downloaded: false,
      playbackPosition: 0,
      completed: false,
    }];
  });

  return { podcast, episodes };
}

export async function fetchAndParseFeed(rssUrl: string): Promise<{
  podcast: Podcast;
  episodes: Episode[];
}> {
  const normalizedUrl = normalizeFeedUrl(rssUrl);
  try {
    const response = await corsFetch(normalizedUrl);
    return parseXmlFeed(await response.text(), normalizedUrl);
  } catch (primaryError) {
    try {
      return await fetchViaRss2Json(normalizedUrl);
    } catch (fallbackError) {
      throw new Error(
        `Failed to add feed. ${getErrorMessage(primaryError)}. ${getErrorMessage(fallbackError)}`
      );
    }
  }
}

export async function subscribeToPodcast(rssUrl: string) {
  const { podcast, episodes } = await fetchAndParseFeed(rssUrl);
  const newEpisodeIds = await storeFeed(podcast, episodes);
  return {
    podcast,
    newEpisodeIds: await newestEpisodeIds(newEpisodeIds),
  };
}

export async function refreshPodcast(podcastId: string) {
  const podcast = await db.podcasts.get(podcastId);
  if (!podcast) throw new Error("Podcast not found");

  const { podcast: updated, episodes } = await fetchAndParseFeed(podcast.rssUrl);
  const newEpisodeIds = await storeFeed(
    { ...updated, id: podcastId },
    episodes.map((episode) => ({ ...episode, podcastId }))
  );

  return newestEpisodeIds(newEpisodeIds);
}

async function newestEpisodeIds(episodeIds: string[]): Promise<string[]> {
  const episodes = await db.episodes.bulkGet(episodeIds);
  return episodes
    .filter((episode): episode is Episode => Boolean(episode))
    .sort((a, b) => b.pubDate - a.pubDate)
    .slice(0, 3)
    .map((episode) => episode.id);
}

async function storeFeed(
  podcast: Podcast,
  episodes: Episode[]
): Promise<string[]> {
  const newEpisodeIds: string[] = [];
  const staleAudioUrls: string[] = [];

  await db.transaction("rw", db.podcasts, db.episodes, async () => {
    await db.podcasts.put(podcast);

    for (const feedEpisode of episodes) {
      let episode = { ...feedEpisode, podcastId: podcast.id };
      const legacyCollision = await db.episodes.get(episode.id);
      const scopedId = hashString(`${podcast.id}:${episode.id}`);
      const existingScopedEpisode = await db.episodes.get(scopedId);
      if (
        (legacyCollision && legacyCollision.podcastId !== podcast.id) ||
        existingScopedEpisode?.podcastId === podcast.id
      ) {
        episode = {
          ...episode,
          id: scopedId,
        };
      }

      const existing = await db.episodes.get(episode.id);
      if (!existing) {
        await db.episodes.put(episode);
        newEpisodeIds.push(episode.id);
        continue;
      }

      const audioChanged = existing.audioUrl !== episode.audioUrl;
      if (audioChanged && existing.downloaded) {
        staleAudioUrls.push(existing.audioUrl);
      }

      await db.episodes.update(episode.id, {
        podcastId: podcast.id,
        title: episode.title,
        description: episode.description,
        audioUrl: episode.audioUrl,
        pubDate: episode.pubDate,
        duration: episode.duration,
        ...(audioChanged ? {
          downloaded: false,
          downloadPending: false,
          localBlob: undefined,
        } : {}),
      });
    }
  });

  await Promise.allSettled(staleAudioUrls.map(removeCachedAudio));
  return newEpisodeIds;
}

export async function unsubscribe(podcastId: string) {
  const episodes = await db.episodes.where("podcastId").equals(podcastId).toArray();
  await Promise.allSettled(
    episodes.map((episode) => removeCachedAudio(episode.audioUrl))
  );
  await db.transaction("rw", db.podcasts, db.episodes, async () => {
    await db.episodes.where("podcastId").equals(podcastId).delete();
    await db.podcasts.delete(podcastId);
  });
}
