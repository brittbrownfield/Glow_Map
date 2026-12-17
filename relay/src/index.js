// Glow Map relay: a tiny stand-in for ntfy.sh, speaking the same two calls the app and the
// partner page already use, so they only swap the address.
//   POST /<topic>                      body: one message (a short JSON string)
//   GET  /<topic>/json?poll=1&since=all  the last 12 hours, one JSON event per line
// Each topic is its own Durable Object, so a channel's messages stay in order and private to it.

const KEEP_MS = 12 * 60 * 60 * 1000;
const MAX_MESSAGES = 200;
const MAX_BODY = 4096;
const POSTS_PER_HOUR = 120;
const TOPIC = /^[A-Za-z0-9_-]{16,64}$/;

const cors = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Methods": "GET, POST, OPTIONS",
  "Access-Control-Allow-Headers": "Content-Type",
  "Access-Control-Max-Age": "86400",
};

const reply = (body, status = 200, type = "application/json") =>
  new Response(body, { status, headers: { ...cors, "Content-Type": type, "Cache-Control": "no-store" } });

export default {
  async fetch(request, env) {
    if (request.method === "OPTIONS") return new Response(null, { status: 204, headers: cors });
    const url = new URL(request.url);
    const parts = url.pathname.split("/").filter(Boolean);
    if (parts.length === 0) return reply("Glow Map relay\n", 200, "text/plain");
    const topic = parts[0];
    if (!TOPIC.test(topic)) return reply('{"error":"bad channel"}', 404);
    const reading = parts.length === 2 && parts[1] === "json" && request.method === "GET";
    const writing = parts.length === 1 && request.method === "POST";
    if (!reading && !writing) return reply('{"error":"not found"}', 404);
    const stub = env.TOPICS.get(env.TOPICS.idFromName(topic));
    return stub.fetch(request);
  },
};

export class Topic {
  constructor(state) {
    this.sql = state.storage.sql;
    this.sql.exec("CREATE TABLE IF NOT EXISTS msg (id TEXT PRIMARY KEY, time INTEGER, body TEXT)");
  }

  async fetch(request) {
    const now = Date.now();
    this.sql.exec("DELETE FROM msg WHERE time < ?", now - KEEP_MS);
    if (request.method === "POST") {
      const body = await request.text();
      if (!body || body.length > MAX_BODY) return reply('{"error":"message too long"}', 413);
      const recent = this.sql.exec("SELECT COUNT(*) AS n FROM msg WHERE time > ?", now - 3600_000).one().n;
      if (recent >= POSTS_PER_HOUR) return reply('{"error":"too many messages, try again later"}', 429);
      const id = crypto.randomUUID().replace(/-/g, "").slice(0, 12);
      this.sql.exec("INSERT INTO msg (id, time, body) VALUES (?, ?, ?)", id, now, body);
      this.sql.exec(
        "DELETE FROM msg WHERE id NOT IN (SELECT id FROM msg ORDER BY time DESC LIMIT ?)",
        MAX_MESSAGES
      );
      return reply(JSON.stringify({ id, time: Math.floor(now / 1000), event: "message" }));
    }
    const rows = this.sql.exec("SELECT id, time, body FROM msg ORDER BY time ASC").toArray();
    const lines = rows.map((r) =>
      JSON.stringify({ id: r.id, time: Math.floor(r.time / 1000), event: "message", message: r.body })
    );
    return reply(lines.join("\n") + (lines.length ? "\n" : ""), 200, "application/x-ndjson");
  }
}
