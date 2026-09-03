import { afterEach, describe, it, expect, vi } from "vitest";
import {
  fetchAndParseFeed,
  hashString,
  parseDuration,
} from "../rssService";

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
