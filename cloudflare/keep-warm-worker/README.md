# ClearPath Keep-Warm Cloudflare Worker (Free Tier)

Keeps your Render backend awake 24/7 by sending a lightweight `GET /api/health` ping every **10 minutes** using Cloudflare's free Cron Triggers (no custom domain or credit card required).

## Setup in 2 Minutes (Browser Dashboard Only)

1. Sign in at [dash.cloudflare.com](https://dash.cloudflare.com/) (free account).
2. Go to **Compute (Workers) → Workers & Pages → Create → Create Worker** (use the "Hello World" template).
3. Name it `clearpath-keep-warm`, click **Deploy**, then click **Edit code**.
4. Paste the entire contents of `worker.js` into the editor and click **Deploy**.
5. Go to the Worker's **Settings → Triggers → Cron Triggers → Add**, enter:
   ```text
   */10 * * * *
   ```
   and click **Add Trigger**.

## Verify
- Open your Worker's `https://clearpath-keep-warm.<your-subdomain>.workers.dev` URL in a browser.
- You should see JSON with `"status": 200`, `"ok": true`, and `"latencyMs"`.
