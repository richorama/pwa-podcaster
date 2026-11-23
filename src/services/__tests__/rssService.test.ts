import "fake-indexeddb/auto";
import { afterEach, beforeEach, describe, it, expect, vi } from "vitest";
import {
  fetchAndParseFeed,
  hashString,
  parseDuration,
  refreshPodcast,
  subscribeToPodcast,
} from "../rssService";
import { db } from "../db";

beforeEach(async () => {
  await db.podcasts.clear();
  await db.episodes.clear();
});

afterEach(() => {
  vi.unstubAllGlobals();
});

describe("hashString", () => {
  it("returns consistent hash for the same input", () => {
    const h1 = hashString("https://example.com/feed.xml");
    const h2 = hashString("https://example.com/feed.xml");
    expect(h1).toBe(h2);
  });

  it("returns different hashes for different inputs", () => {
    const h1 = hashString("https://example.com/feed1.xml");
    const h2 = hashString("https://example.com/feed2.xml");
    expect(h1).not.toBe(h2);
  });

  it("returns a non-empty string", () => {
    const h = hashString("test");
    expect(h.length).toBeGreaterThan(0);
  });
});

describe("parseDuration", () => {
  it("returns 0 for undefined", () => {
    expect(parseDuration(undefined)).toBe(0);
  });

  it("returns 0 for empty string", () => {
    expect(parseDuration("")).toBe(0);
  });

  it("parses numeric value directly", () => {
    expect(parseDuration(300)).toBe(300);
  });

  it("parses HH:MM:SS format", () => {
    expect(parseDuration("1:30:00")).toBe(5400);
  });

  it("parses MM:SS format", () => {
    expect(parseDuration("45:30")).toBe(2730);
  });

  it("parses plain seconds string", () => {
    expect(parseDuration("120")).toBe(120);
  });

  it("handles 0:00:30 (30 seconds)", () => {
    expect(parseDuration("0:00:30")).toBe(30);
  });

  it("returns 0 for malformed durations", () => {
    expect(parseDuration("1:not-a-number")).toBe(0);
    expect(parseDuration(-10)).toBe(0);
  });
});

describe("fetchAndParseFeed", () => {
  it("parses a directly accessible RSS feed", async () => {
    vi.stubGlobal("fetch", vi.fn().mockResolvedValue(
      new Response(`<?xml version="1.0"?>
        <rss><channel>
          <title>Test Podcast</title>
          <item>
            <title>Episode One</title>
            <guid>episode-1</guid>
            <enclosure url="https://example.com/one.m4a" type="audio/mp4"/>
            <itunes:duration>00:01:30</itunes:duration>
          </item>
        </channel></rss>`, { status: 200 })
    ));

    const result = await fetchAndParseFeed("https://example.com/feed.xml");

    expect(result.podcast.title).toBe("Test Podcast");
    expect(result.episodes).toHaveLength(1);
    expect(result.episodes[0]).toMatchObject({
      title: "Episode One",
      audioUrl: "https://example.com/one.m4a",
      duration: 90,
    });
  });

  describe("feed persistence", () => {
    it("keeps episodes from different podcasts when their GUIDs collide", async () => {
      vi.stubGlobal("fetch", vi.fn((url: string) => Promise.resolve(
        new Response(`<?xml version="1.0"?>
          <rss><channel>
            <title>${url.includes("one") ? "One" : "Two"}</title>
            <item>
              <title>Episode</title>
              <guid>1</guid>
              <enclosure url="https://example.com/${url.includes("one") ? "one" : "two"}.mp3"/>
            </item>
          </channel></rss>`, { status: 200 })
      )));

      await subscribeToPodcast("https://example.com/one.xml");
      await subscribeToPodcast("https://example.com/two.xml");

      const episodes = await db.episodes.toArray();
      expect(episodes).toHaveLength(2);
      expect(new Set(episodes.map((episode) => episode.podcastId)).size).toBe(2);

      const firstPodcast = await db.podcasts
        .where("rssUrl")
        .equals("https://example.com/one.xml")
        .first();
      const secondPodcast = await db.podcasts
        .where("rssUrl")
        .equals("https://example.com/two.xml")
        .first();
      const secondEpisodeId = episodes.find(
        (episode) => episode.podcastId === secondPodcast?.id
      )?.id;

      await db.episodes.where("podcastId").equals(firstPodcast!.id).delete();
      await db.podcasts.delete(firstPodcast!.id);
      await refreshPodcast(secondPodcast!.id);

      const refreshedEpisodes = await db.episodes.toArray();
      expect(refreshedEpisodes).toHaveLength(1);
      expect(refreshedEpisodes[0].id).toBe(secondEpisodeId);
    });

    it("refreshes episode metadata while preserving playback state", async () => {
      let updated = false;
      vi.stubGlobal("fetch", vi.fn(() => Promise.resolve(
        new Response(`<?xml version="1.0"?>
          <rss><channel>
            <title>Podcast</title>
            <item>
              <title>${updated ? "Corrected title" : "Original title"}</title>
              <guid>episode-1</guid>
              <enclosure url="https://example.com/${updated ? "new" : "old"}.mp3"/>
            </item>
          </channel></rss>`, { status: 200 })
      )));

      const { podcast } = await subscribeToPodcast("https://example.com/feed.xml");
      const [episode] = await db.episodes.toArray();
      await db.episodes.update(episode.id, {
        playbackPosition: 123,
        completed: true,
        downloaded: true,
        localBlob: new Blob(["audio"]),
      });

      updated = true;
      await refreshPodcast(podcast.id);

      const refreshed = await db.episodes.get(episode.id);
      expect(refreshed).toMatchObject({
        title: "Corrected title",
        audioUrl: "https://example.com/new.mp3",
        playbackPosition: 123,
        completed: true,
        downloaded: false,
      });
      expect(refreshed?.localBlob).toBeUndefined();
    });
  });

  it("uses the JSON fallback when browser CORS fetches fail", async () => {
    const fetchMock = vi.fn((url: string) => {
      if (url.startsWith("https://api.rss2json.com/")) {
        return Promise.resolve(new Response(JSON.stringify({
          status: "ok",
          feed: {
            title: "RA Tech Podcast",
            description: "Technical briefings",
            image: "",
          },
          items: [{
            title: "Azure API Center for AI Agent Tools",
            guid: "episode-guid",
            pubDate: "2026-09-03 09:57:25",
            description: "Episode description",
            enclosure: {
              link: "https://example.com/episode.m4a",
              duration: 1219,
            },
          }],
        }), { status: 200 }));
      }
      return Promise.reject(new TypeError("Failed to fetch"));
    });
    vi.stubGlobal("fetch", fetchMock);

    const result = await fetchAndParseFeed(
      "https://ratechpodcastc7658.z33.web.core.windows.net/rss.xml"
    );

    expect(result.podcast.title).toBe("RA Tech Podcast");
    expect(result.episodes[0]).toMatchObject({
      title: "Azure API Center for AI Agent Tools",
      audioUrl: "https://example.com/episode.m4a",
      duration: 1219,
    });
    expect(fetchMock).toHaveBeenCalledWith(
      expect.stringContaining("api.rss2json.com"),
      expect.objectContaining({ signal: expect.any(AbortSignal) })
    );
  });

  it("rejects non-HTTP feed URLs before fetching", async () => {
    const fetchMock = vi.fn();
    vi.stubGlobal("fetch", fetchMock);

    await expect(fetchAndParseFeed("file:///tmp/feed.xml"))
      .rejects.toThrow("must use HTTP or HTTPS");
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it("uses the unauthenticated item limit and bypasses stale converter caches without changing feed identity", async () => {
    let timestamp = 1_800_000_000_000;
    vi.spyOn(Date, "now").mockImplementation(() => timestamp);
    const rssUrl = "https://example.com/feed.xml?format=rss";
    const requestedFeeds: string[] = [];
    const fetchMock = vi.fn((url: string) => {
      if (!url.startsWith("https://api.rss2json.com/")) {
        return Promise.reject(new TypeError("Failed to fetch"));
      }
      const endpoint = new URL(url);
      if (Number(endpoint.searchParams.get("count")) > 100) {
        return Promise.resolve(new Response("Item limit exceeded", { status: 422 }));
      }
      const requestedFeed = endpoint.searchParams.get("rss_url")!;
      requestedFeeds.push(requestedFeed);
      const fresh = new URL(requestedFeed).searchParams.get("_podcaster_refresh")
        === String(timestamp);
      return Promise.resolve(new Response(JSON.stringify({
        status: "ok",
        feed: { title: "Test Podcast" },
        items: fresh ? [{
          title: "New episode",
          guid: "new-episode",
          enclosure: { link: "https://example.com/new.m4a" },
        }] : [],
      }), { status: 200 }));
    });
    vi.stubGlobal("fetch", fetchMock);

    try {
      const first = await fetchAndParseFeed(rssUrl);
      timestamp += 1000;
      const second = await fetchAndParseFeed(rssUrl);

      expect(first.episodes[0].title).toBe("New episode");
      expect(second.episodes[0].title).toBe("New episode");
      expect(second.podcast).toMatchObject({
        id: hashString(rssUrl),
        rssUrl,
      });
      expect(second.episodes[0].id).toBe(first.episodes[0].id);
      expect(requestedFeeds[0]).not.toBe(requestedFeeds[1]);
      for (const requestedFeed of requestedFeeds) {
        expect(new URL(requestedFeed).searchParams.get("format")).toBe("rss");
      }
    } finally {
      vi.restoreAllMocks();
    }
  });

  it("skips JSON feed items without an audio enclosure", async () => {
    const fetchMock = vi.fn((url: string) => {
      if (url.startsWith("https://api.rss2json.com/")) {
        return Promise.resolve(new Response(JSON.stringify({
          status: "ok",
          feed: { title: "Test Podcast" },
          items: [{
            title: "Article only",
            link: "https://example.com/article",
          }],
        }), { status: 200 }));
      }
      return Promise.reject(new TypeError("Failed to fetch"));
    });
    vi.stubGlobal("fetch", fetchMock);

    const result = await fetchAndParseFeed("https://example.com/feed.xml");

    expect(result.episodes).toEqual([]);
  });
});
