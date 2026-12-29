# FreeListen server patch for FreeStrum Spotify track import

This patch adds the two authenticated endpoints that FreeStrum needs. The upstream FreeListen repository is currently read-only to the connected GitHub integration, so these changes are supplied here for the FreeListen installation on your server. Do not put Spotify client secrets in FreeStrum.

## 1. Add the audio-file endpoint

In `backend/server.js`, place this route immediately after the existing `GET /api/library` route (after its closing `});`). It uses the existing `resolveLibraryPath()` helper, so callers cannot request files outside the configured audio library.

```js
// FreeStrum: authenticated audio-file retrieval.
// The mobile client downloads the file through its native bridge and analyzes
// it locally. The path is a library-relative path, never an absolute path.
app.get("/api/library/file", (req, res) => {
  const relpath = typeof req.query.path === "string" ? req.query.path : "";
  const resolved = resolveLibraryPath(relpath);
  if (!resolved) {
    return res.status(400).json({ error: "Not a valid audio library path" });
  }
  if (!fs.existsSync(resolved) || !fs.statSync(resolved).isFile()) {
    return res.status(404).json({ error: "Audio file not found" });
  }
  const ext = path.extname(resolved).toLowerCase();
  const types = {
    ".mp3": "audio/mpeg", ".m4a": "audio/mp4", ".aac": "audio/aac",
    ".wav": "audio/wav", ".ogg": "audio/ogg", ".opus": "audio/ogg",
    ".flac": "audio/flac", ".webm": "audio/webm",
  };
  res.set("Content-Type", types[ext] || "application/octet-stream");
  res.set("Cache-Control", "private, no-store");
  res.sendFile(resolved, err => {
    if (err && !res.headersSent) {
      console.error("FreeStrum audio transfer failed:", err.message || err);
      res.status(500).json({ error: "Could not transfer audio file" });
    }
  });
});
```

## 2. Add individual Spotify track metadata lookup

Place this route after the existing `getSpotifyToken()` function and before the download queue routes. The official Web API is preferred when Spotify credentials are configured. Otherwise, it uses Spotify's public track embed metadata. Neither path downloads Spotify audio.

```js
// FreeStrum: resolve one Spotify track URL into metadata for the download queue.
app.get("/api/track", async (req, res) => {
  try {
    const raw = typeof req.query.url === "string" ? req.query.url.trim() : "";
    let trackId = "";
    const uri = raw.match(/^spotify:track:([A-Za-z0-9]+)$/);
    if (uri) {
      trackId = uri[1];
    } else {
      let parsed;
      try { parsed = new URL(raw); } catch {
        return res.status(400).json({ error: "Enter a valid Spotify track link" });
      }
      if (!["open.spotify.com", "www.open.spotify.com"].includes(parsed.hostname.toLowerCase())) {
        return res.status(400).json({ error: "Only Spotify track links are supported" });
      }
      const match = parsed.pathname.match(/^\/(?:intl-[a-z]{2}\/)?track\/([A-Za-z0-9]+)/i);
      if (!match) return res.status(400).json({ error: "That Spotify link is not an individual track" });
      trackId = match[1];
    }

    if (settings.spotifyClientId && settings.spotifyClientSecret) {
      const token = await getSpotifyToken();
      const response = await fetch("https://api.spotify.com/v1/tracks/" + encodeURIComponent(trackId), {
        headers: { Authorization: "Bearer " + token },
      });
      if (!response.ok) throw new Error("Spotify track lookup failed (" + response.status + ")");
      const track = await response.json();
      return res.json({
        id: track.id,
        title: track.name,
        artist: (track.artists || []).map(a => a.name).join(", "),
        album: track.album?.name || "",
        year: (track.album?.release_date || "").slice(0, 4),
        trackNumber: track.track_number || null,
        coverArtUrl: track.album?.images?.[1]?.url || track.album?.images?.[0]?.url || "",
        durationMs: track.duration_ms || null,
        spotifyUrl: track.external_urls?.spotify || raw,
      });
    }

    const response = await fetch("https://open.spotify.com/embed/track/" + encodeURIComponent(trackId), {
      headers: { "User-Agent": "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Safari/537.36" },
    });
    if (!response.ok) throw new Error("Spotify track metadata page returned " + response.status);
    const html = await response.text();
    const match = html.match(/<script id="__NEXT_DATA__" type="application\/json">([\s\S]*?)<\/script>/);
    if (!match) throw new Error("Spotify did not expose track metadata in its embed page");
    const data = JSON.parse(match[1]);
    const entity = data?.props?.pageProps?.state?.data?.entity;
    const title = entity?.title || entity?.name || "";
    const artist = entity?.subtitle || (entity?.artists || []).map(a => a.name).filter(Boolean).join(", ");
    const coverArtUrl = entity?.coverArt?.sources?.[0]?.url || entity?.visualIdentity?.image?.[0]?.url || "";
    if (!title || !artist) throw new Error("Spotify track metadata was incomplete. Configure Spotify API credentials on FreeListen and retry.");
    return res.json({
      id: trackId, title, artist,
      album: entity?.album?.name || "",
      year: (entity?.releaseDate?.isoString || entity?.releaseDate?.precision || "").slice(0, 4),
      trackNumber: entity?.trackNumber || null,
      coverArtUrl,
      spotifyUrl: "https://open.spotify.com/track/" + trackId,
    });
  } catch (err) {
    console.error("Spotify track lookup failed:", err.message || err);
    res.status(502).json({ error: err.message || "Spotify track lookup failed" });
  }
});
```

## 3. Verify the server endpoints

After applying the routes and restarting FreeListen:

- Sign in from FreeStrum.
- Paste a Spotify **track** URL and tap **Import song & generate chords**.
- Confirm `GET /api/track?url=...` returns title and artist.
- Confirm `GET /api/activity` changes the matching download to `completed`.
- Confirm `GET /api/library/file?path=...` returns audio bytes when signed in.

The existing `POST /api/download` endpoint searches the FreeListen-configured source using the metadata query. The resulting file is saved in FreeListen's library, then transferred to the phone for local chord analysis. Spotify itself does not supply the downloadable audio. Use only audio that you are authorized to download from the configured source.

The FreeStrum client currently expects these routes. Without this server patch, individual Spotify import will report that the track lookup endpoint is unavailable; playlist loading and the rest of FreeStrum remain separate.
