/**
 * ClearPath Keep-Warm Cloudflare Worker (100% Free Tier)
 * Runs on a Cron Trigger every 10 minutes to prevent Render free-tier spin-down.
 * Deploy for free via Cloudflare Dashboard -> Workers & Pages -> Create Worker.
 */

const DEFAULT_TARGET = "https://clearpath-m8dk.onrender.com/api/health";
const FALLBACK_TARGET = "https://clearpath-m8dk.onrender.com/";

async function pingRender(targetUrl) {
  const startedAt = Date.now();
  const headers = {
    "User-Agent": "ClearPath-Cloudflare-KeepWarm/1.0",
    "Cache-Control": "no-cache"
  };

  let res = await fetch(targetUrl, { method: "GET", headers });
  let usedFallback = false;

  // Fallback to root HTML if /api/health isn't deployed yet
  if (res.status === 404 && targetUrl !== FALLBACK_TARGET) {
    usedFallback = true;
    res = await fetch(FALLBACK_TARGET, { method: "GET", headers });
  }

  return {
    ok: res.ok,
    status: res.status,
    usedFallback,
    latencyMs: Date.now() - startedAt,
    checkedAt: new Date().toISOString()
  };
}

export default {
  async scheduled(event, env, ctx) {
    const target = (env && env.RENDER_HEALTH_URL) || DEFAULT_TARGET;
    ctx.waitUntil(
      pingRender(target)
        .then((result) => console.log("Keep-warm result:", JSON.stringify(result)))
        .catch((err) => console.error("Keep-warm failed:", err && err.message ? err.message : err))
    );
  },

  async fetch(request, env) {
    const target = (env && env.RENDER_HEALTH_URL) || DEFAULT_TARGET;
    try {
      const result = await pingRender(target);
      return new Response(JSON.stringify({ service: "clearpath-keep-warm", target, ...result }, null, 2), {
        status: result.ok ? 200 : 502,
        headers: { "content-type": "application/json; charset=utf-8" }
      });
    } catch (err) {
      return new Response(JSON.stringify({ service: "clearpath-keep-warm", error: String(err) }, null, 2), {
        status: 502,
        headers: { "content-type": "application/json; charset=utf-8" }
      });
    }
  }
};
