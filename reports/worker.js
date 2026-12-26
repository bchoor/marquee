// The drop box for diagnostics the app sends (Settings, App, "Send diagnostics"). It only takes reports in: no
// route reads or lists them. The maintainer reads them with the account's own KV access. Each is deleted after 7 days.
const MAX_BYTES = 262144;
const KEEP_SECONDS = 7 * 24 * 3600;
const KINDS = ["player", "thumbnails", "crash", "manual"];

const reply = (status) => new Response(null, { status });

export default {
  async fetch(request, env) {
    if (request.method !== "POST" || new URL(request.url).pathname !== "/v1/report") return reply(404);
    const caller = request.headers.get("cf-connecting-ip") || "unknown";
    if (!(await env.PER_CALLER.limit({ key: caller })).success) return reply(429);
    if (!(await env.ALL.limit({ key: "all" })).success) return reply(429);
    const kind = request.headers.get("x-report-kind");
    if (!KINDS.includes(kind)) return reply(400);

    // read no more than the cap, whatever the request says its length is
    const parts = [];
    let bytes = 0;
    for await (const part of request.body || []) {
      bytes += part.byteLength;
      if (bytes > MAX_BYTES) return reply(413);
      parts.push(part);
    }
    if (!bytes) return reply(400);

    const word = (name) => (request.headers.get(name) || "").replace(/[^A-Za-z0-9 ._()\-]/g, "").slice(0, 60);
    const at = new Date().toISOString();
    await env.REPORTS.put(`${at}_${crypto.randomUUID().slice(0, 8)}`, await new Blob(parts).text(), {
      expirationTtl: KEEP_SECONDS,
      metadata: { kind, model: word("x-report-model"), version: word("x-report-version"), bytes },
    });
    return reply(204);
  },
};
