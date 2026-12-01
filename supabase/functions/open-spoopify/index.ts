// Web fallback landing page & Android App Links (.well-known/assetlinks.json) handler for `open.spoopify`
// Deploy with: `supabase functions deploy open-spoopify --no-verify-jwt`

import { createClient } from "https://esm.sh/@supabase/supabase-js@2";

const PACKAGE_NAME = "com.spoopify.music";
// Includes debug/current signing certificate SHA-256 and alternate keystore SHA-256.
const SHA256_CERT_FINGERPRINTS = [
  "42:48:A2:2A:55:9C:7B:11:41:03:44:4D:18:9E:8A:AC:2C:04:73:CB:26:2E:CD:21:C4:EF:8A:7F:63:FC:0E:56",
  "39:28:78:55:C6:00:78:AC:AA:BF:7F:86:57:71:FF:3F:D2:6D:D0:94:42:52:5A:F3:26:0E:34:48:3A:B8:04:39",
];
const DOWNLOAD_URL = Deno.env.get("SPOOPIFY_DOWNLOAD_URL") || "https://spoopify.pages.dev";

function escapeHtml(text: string): string {
  return text
    .replaceAll("&", "&amp;")
    .replaceAll("<", "&lt;")
    .replaceAll(">", "&gt;")
    .replaceAll('"', "&quot;")
    .replaceAll("'", "&#39;");
}

function buildAppLaunchScript(deepLink: string, autoLaunch: boolean): string {
  if (!autoLaunch || !deepLink.startsWith("spoopify://")) return "";
  return `<script>
  (function() {
    var ua = navigator.userAgent || "";
    var custom = ${JSON.stringify(deepLink)};
    var pathPart = custom.replace(/^spoopify:\\/\\//, "");
    var webFallback = location.href + (location.search ? "&" : "?") + "web=1";
    var target = /Android/i.test(ua)
      ? "intent://" + pathPart + "#Intent;scheme=spoopify;package=${PACKAGE_NAME};S.browser_fallback_url=" + encodeURIComponent(webFallback) + ";end"
      : custom;
    var btn = document.getElementById("open-app-btn");
    if (btn) btn.setAttribute("href", target);
    setTimeout(function() { location.href = target; }, 50);
  })();
  </script>`;
}

function renderHtml(
  title: string,
  subtitle: string,
  artUrl: string | null,
  deepLink: string,
  tracksHtml = "",
  status = 200,
  autoLaunch = false
): Response {
  const safeArt = artUrl && /^https?:\/\//i.test(artUrl)
    ? `<img src="${escapeHtml(artUrl)}" alt="Cover" style="width:180px;height:180px;border-radius:12px;object-fit:cover;margin-bottom:20px;box-shadow:0 12px 36px rgba(0,0,0,.5);" />`
    : `<div style="width:180px;height:180px;border-radius:12px;background:#242424;display:flex;align-items:center;justify-content:center;font-size:48px;margin:0 auto 20px;">♪</div>`;

  const html = `<!doctype html>
<html lang="en">
<head>
  <meta charset="utf-8" />
  <meta name="viewport" content="width=device-width,initial-scale=1" />
  <title>${escapeHtml(title)} • Spoopify</title>
  <style>
    body { margin:0; font-family:-apple-system,BlinkMacSystemFont,"Segoe UI",Roboto,sans-serif; background:#121212; color:#fff; display:flex; justify-content:center; padding:32px 16px; }
    .card { width:100%; max-width:440px; background:#181818; border-radius:18px; padding:28px 22px; text-align:center; box-shadow:0 16px 40px rgba(0,0,0,.45); }
    .btn { display:block; width:100%; box-sizing:border-box; padding:14px 18px; border-radius:999px; font-weight:700; text-decoration:none; margin-top:12px; }
    .primary { background:#1DB954; color:#000; }
    .secondary { background:#2A2A2A; color:#fff; }
    .tracks { text-align:left; margin-top:20px; border-top:1px solid #2A2A2A; padding-top:12px; max-height:280px; overflow:auto; }
    .track { padding:8px 0; font-size:14px; border-bottom:1px solid #222; }
    .muted { color:#B3B3B3; font-size:13px; }
  </style>
</head>
<body>
  <div class="card">
    ${safeArt}
    <div style="color:#1DB954;font-size:12px;font-weight:700;letter-spacing:.08em;">SPOOPIFY</div>
    <h1 style="font-size:22px;margin:8px 0 6px;">${escapeHtml(title)}</h1>
    <p class="muted" style="margin:0 0 18px;">${escapeHtml(subtitle)}</p>
    <a id="open-app-btn" class="btn primary" href="${escapeHtml(deepLink)}">Open in Spoopify</a>
    <a class="btn secondary" href="${escapeHtml(DOWNLOAD_URL)}">Get Spoopify for Android</a>
    ${tracksHtml}
  </div>
  ${buildAppLaunchScript(deepLink, autoLaunch)}
</body>
</html>`;
  return new Response(html, { status, headers: { "Content-Type": "text/html; charset=utf-8" } });
}

Deno.serve(async (req: Request) => {
  const url = new URL(req.url);
  const path = url.pathname
    .replace(/^\/functions\/v1\/open-spoopify/, "")
    .replace(/^\/open-spoopify/, "") || "/";

  if (path === "/.well-known/assetlinks.json") {
    const body = [
      {
        relation: ["delegate_permission/common.handle_all_urls"],
        target: {
          namespace: "android_app",
          package_name: PACKAGE_NAME,
          sha256_cert_fingerprints: SHA256_CERT_FINGERPRINTS,
        },
      },
    ];
    return new Response(JSON.stringify(body), {
      status: 200,
      headers: { "Content-Type": "application/json; charset=utf-8" },
    });
  }

  const supabaseUrl = Deno.env.get("SUPABASE_URL") || "https://stbvqjxihectfrtaenyo.supabase.co";
  let supabaseKey = Deno.env.get("SUPABASE_ANON_KEY") || "";
  if (!supabaseKey) {
    try {
      const pubKeys = JSON.parse(Deno.env.get("SUPABASE_PUBLISHABLE_KEYS") || "{}");
      supabaseKey = pubKeys.default || "";
    } catch {
      supabaseKey = "";
    }
  }
  if (!supabaseKey) {
    supabaseKey = Deno.env.get("SUPABASE_PUBLISHABLE_KEY") || "";
  }

  const supabase = createClient(supabaseUrl, supabaseKey, {
    global: {
      fetch: (input: RequestInfo | URL, init?: RequestInit) => {
        const headers = new Headers(init?.headers);
        if (headers.get("Authorization")?.startsWith("Bearer sb_")) {
          headers.delete("Authorization");
        }
        return fetch(input, { ...init, headers });
      },
    },
  });

  const shouldAutoLaunch = !url.searchParams.has("web");

  if (path === "/song" || path.startsWith("/song/")) {
    const songMatch = path.match(/^\/song\/([A-Za-z0-9_-]{8,40})\/?$/i);
    if (!songMatch) {
      return renderHtml(
        "Invalid Song Link",
        "This Spoopify song link is missing an ID or has an invalid format.",
        null,
        DOWNLOAD_URL,
        "",
        400
      );
    }
    const shareId = songMatch[1];
    const { data, error } = await supabase.rpc("get_shared_song", {
      p_share_id: shareId,
    });
    const song = Array.isArray(data) ? data[0] : data;

    if (error || !song || !song.title) {
      return renderHtml(
        "Song Unavailable",
        "This Spoopify link is invalid or was removed.",
        null,
        DOWNLOAD_URL,
        "",
        404
      );
    }
    return renderHtml(
      song.title,
      song.artist || "Unknown Artist",
      song.artwork_url,
      `spoopify://song/${encodeURIComponent(shareId)}`,
      "",
      200,
      shouldAutoLaunch
    );
  }

  if (path === "/jam" || path.startsWith("/jam/")) {
    const jamMatch = path.match(/^\/jam\/([A-Za-z0-9]{6,12})\/?$/i);
    if (!jamMatch) {
      return renderHtml(
        "Invalid Jam Invite",
        "This Spoopify Jam invite link is missing a room code.",
        null,
        DOWNLOAD_URL,
        "",
        400
      );
    }
    const roomCode = jamMatch[1].toUpperCase();
    const pass = url.searchParams.get("pass") || url.searchParams.get("passcode") || url.searchParams.get("p");
    const jamDeepLink = pass
      ? `spoopify://jam/${encodeURIComponent(roomCode)}?pass=${encodeURIComponent(pass)}`
      : `spoopify://jam/${encodeURIComponent(roomCode)}`;
    return renderHtml(
      `Join Spoopify Jam (${roomCode})`,
      "Tap below to jump straight into the live listening room.",
      null,
      jamDeepLink,
      "",
      200,
      shouldAutoLaunch
    );
  }

  if (path === "/playlist" || path.startsWith("/playlist/")) {
    const playlistMatch = path.match(/^\/playlist\/([A-Za-z0-9_-]{8,40})\/?$/i);
    if (!playlistMatch) {
      return renderHtml(
        "Invalid Playlist Link",
        "This Spoopify playlist link is missing an ID or has an invalid format.",
        null,
        DOWNLOAD_URL,
        "",
        400
      );
    }
    const shareId = playlistMatch[1];
    const { data, error } = await supabase.rpc("get_shared_playlist", {
      p_share_id: shareId,
    });
    const playlist = Array.isArray(data) ? data[0] : data;

    if (error || !playlist || !playlist.name) {
      return renderHtml(
        "Playlist Unavailable",
        "This Spoopify playlist link is invalid or was removed.",
        null,
        DOWNLOAD_URL,
        "",
        404
      );
    }
    const items = Array.isArray(playlist.tracks)
      ? playlist.tracks
          .map((t: { title?: string; artist?: string }, i: number) =>
            `<div class="track"><strong>${i + 1}. ${escapeHtml(t.title || "Track")}</strong><div class="muted">${escapeHtml(t.artist || "")}</div></div>`
          )
          .join("")
      : "";
    const tracksHtml = items ? `<div class="tracks">${items}</div>` : "";
    return renderHtml(
      playlist.name,
      `${playlist.track_count ?? 0} songs${playlist.description ? " • " + playlist.description : ""}`,
      playlist.artwork_url,
      `spoopify://playlist/${encodeURIComponent(shareId)}`,
      tracksHtml,
      200,
      shouldAutoLaunch
    );
  }

  return renderHtml("Spoopify Music", "Listen together and share playlists seamlessly.", null, DOWNLOAD_URL);
});
