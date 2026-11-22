import { describe, it, expect, vi, beforeEach } from "vitest";

// Mock the db module
vi.mock("../db", () => {
  const episodes = new Map<string, any>();
  return {
    db: {
      episodes: {
        get: vi.fn((id: string) => Promise.resolve(episodes.get(id))),
        toArray: vi.fn(() => Promise.resolve([...episodes.values()])),
        update: vi.fn((id: string, changes: any) => {
          const existing = episodes.get(id);
          if (existing) episodes.set(id, { ...existing, ...changes });
          return Promise.resolve(1);
        }),
        // Expose for test setup
        _store: episodes,
      },
    },
  };
});

import {
  deleteDownload,
  getAudioUrl,
  reconcileDownloads,
} from "../downloadService";
import { db } from "../db";

const store = (db.episodes as any)._store as Map<string, any>;

beforeEach(() => {
  store.clear();
  vi.clearAllMocks();
});

describe("deleteDownload", () => {
  it("marks episode as not downloaded", async () => {
    store.set("ep1", {
      id: "ep1",
      downloaded: true,
      localBlob: new Blob(["audio"]),
      audioUrl: "https://example.com/ep1.mp3",
    });

    await deleteDownload("ep1");

    expect(db.episodes.update).toHaveBeenCalledWith("ep1", {
      downloaded: false,
      downloadPending: false,
      localBlob: undefined,
    });
  });
});

describe("getAudioUrl", () => {
  it("throws if episode not found", async () => {
    await expect(getAudioUrl("nonexistent")).rejects.toThrow("Episode not found");
  });

  it("returns remote URL when not downloaded", async () => {
    store.set("ep1", {
      id: "ep1",
      downloaded: false,
      audioUrl: "https://example.com/ep1.mp3",
    });

    const url = await getAudioUrl("ep1");
    expect(url).toBe("https://example.com/ep1.mp3");
  });

  it("returns object URL when downloaded", async () => {
    const blob = new Blob(["audio"], { type: "audio/mpeg" });
    store.set("ep1", {
      id: "ep1",
      downloaded: true,
      localBlob: blob,
      audioUrl: "https://example.com/ep1.mp3",
    });

    const url = await getAudioUrl("ep1");
    expect(url).toMatch(/^blob:/);
  });
});

describe("reconcileDownloads", () => {
  it("repairs a completed background download after the app was closed", async () => {
    store.set("ep1", {
      id: "ep1",
      downloaded: false,
      downloadPending: true,
      audioUrl: "https://example.com/ep1.mp3",
    });
    const match = vi.fn().mockResolvedValue(new Response("audio"));
    vi.stubGlobal("caches", {
      open: vi.fn().mockResolvedValue({ match }),
    });

    await reconcileDownloads();

    expect(db.episodes.update).toHaveBeenCalledWith("ep1", {
      downloaded: true,
      downloadPending: false,
    });
  });

  it("clears a stale downloaded flag when browser storage evicts the audio", async () => {
    store.set("ep1", {
      id: "ep1",
      downloaded: true,
      downloadPending: false,
      audioUrl: "https://example.com/ep1.mp3",
    });
    vi.stubGlobal("caches", {
      open: vi.fn().mockResolvedValue({
        match: vi.fn().mockResolvedValue(undefined),
      }),
    });

    await reconcileDownloads();

    expect(db.episodes.update).toHaveBeenCalledWith("ep1", {
      downloaded: false,
      downloadPending: false,
    });
  });
});
