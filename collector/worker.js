const prune = db => db.prepare("DELETE FROM activity WHERE day < date('now','-1 day')").run();

export default {
  async scheduled(_, env) {
    await prune(env.DB);
  },

  async fetch(request, { DB }) {
    const { pathname, search } = new URL(request.url);
    if (search) return new Response(null, { status: 400 });
    if (request.method === "POST" && pathname === "/active") {
      // The app sends an empty POST. Some proxies omit Content-Length for empty bodies.
      if (request.headers.has("Transfer-Encoding") ||
          (request.headers.get("Content-Length") ?? "0") !== "0" ||
          (request.body && !(await request.body.getReader().read()).done)) {
        return new Response(null, { status: 400 });
      }
      await DB.prepare(`INSERT INTO activity(day,total) VALUES(date('now'),1)
        ON CONFLICT(day) DO UPDATE SET total=total+1`).run();
      return new Response(null, { status: 204 });
    }

    if (request.method !== "GET" || !["/yesterday", "/badge.json"].includes(pathname)) {
      return new Response(null, { status: 404 });
    }
    const { day, total } = await DB.prepare(`SELECT date('now','-1 day') AS day,
      (SELECT total FROM activity WHERE day=date('now','-1 day') AND total>=10) AS total`).first();
    const data = pathname === "/yesterday" ? { day, total } : {
      schemaVersion: 1,
      label: "active installs · opt-in",
      message: total === null ? "below threshold" : String(total) + " on " + day,
      color: "6a4cad",
    };
    return Response.json(data, { headers: { "Cache-Control": "no-store" } });
  },
};
