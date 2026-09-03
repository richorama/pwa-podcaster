import { XMLParser } from "fast-xml-parser";
import { db, type Episode, type Podcast } from "./db";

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
  if (typeof raw === "number") return raw;
  const parts = raw.split(":").map(Number);
  if (parts.length === 3) return parts[0] * 3600 + parts[1] * 60 + parts[2];
  if (parts.length === 2) return parts[0] * 60 + parts[1];
  return parseInt(raw, 10) || 0;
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
  const endpoint =
    `https://api.rss2json.com/v1/api.json?rss_url=${encodeURIComponent(rssUrl)}`;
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

  const newEpisodeIds: string[] = [];
  await db.transaction("rw", db.podcasts, db.episodes, async () => {
    await db.podcasts.put(podcast);
    for (const episode of episodes) {
      const existing = await db.episodes.get(episode.id);
      if (!existing) {
        await db.episodes.put(episode);
        newEpisodeIds.push(episode.id);
      }
    }
  });

  // Return the top 3 newest new episodes (already sorted newest-first from feed)
  const top3 = episodes
    .filter((e) => newEpisodeIds.includes(e.id))
    .sort((a, b) => b.pubDate - a.pubDate)
    .slice(0, 3)
    .map((e) => e.id);

  return { podcast, newEpisodeIds: top3 };
}

export async function refreshPodcast(podcastId: string) {
  const podcast = await db.podcasts.get(podcastId);
  if (!podcast) throw new Error("Podcast not found");

  const { podcast: updated, episodes } = await fetchAndParseFeed(podcast.rssUrl);

  const newEpisodeIds: string[] = [];
  await db.transaction("rw", db.podcasts, db.episodes, async () => {
    await db.podcasts.put({ ...updated, id: podcastId });
    for (const episode of episodes) {
      const existing = await db.episodes.get(episode.id);
      if (!existing) {
        await db.episodes.put({ ...episode, podcastId });
        newEpisodeIds.push(episode.id);
      }
    }
  });

  const top3 = episodes
    .filter((e) => newEpisodeIds.includes(e.id))
    .sort((a, b) => b.pubDate - a.pubDate)
    .slice(0, 3)
    .map((e) => e.id);

  return top3;
}

export async function unsubscribe(podcastId: string) {
  const episodes = await db.episodes.where("podcastId").equals(podcastId).toArray();
  const audioCache = "caches" in window
    ? await caches.open("podcast-audio-v1")
    : null;

  await Promise.all(
    episodes.map((episode) => audioCache?.delete(episode.audioUrl))
  );
  await db.transaction("rw", db.podcasts, db.episodes, async () => {
    await db.episodes.where("podcastId").equals(podcastId).delete();
    await db.podcasts.delete(podcastId);
  });
}
