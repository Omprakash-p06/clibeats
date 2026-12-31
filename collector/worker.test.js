import { test } from "node:test";
import assert from "node:assert/strict";
import { DatabaseSync } from "node:sqlite";
import { readFileSync } from "node:fs";
import worker from "./worker.js";

test("only aggregate empty posts, hide small or current totals, prune old days", async () => {
  const db = new DatabaseSync(":memory:");
  db.exec(readFileSync(new URL("./schema.sql", import.meta.url), "utf8"));
  const env = { DB: { prepare(sql) {
    const stmt = db.prepare(sql);
    return { run: () => stmt.run(), first: () => stmt.get() };
  } } };
  const send = (path, options) => worker.fetch(new Request("https://example.org" + path, options), env);
  const get = async path => (await send(path)).json();
  const post = { method: "POST", headers: { "Content-Length": "0" } };
  assert.equal((await send("/active", { method: "POST", body: "abc" })).status, 400);
  assert.equal((await send("/active?id=test", post)).status, 400);
  assert.equal((await send("/active", post)).status, 204);
  assert.equal((await send("/active", post)).status, 204);
  assert.equal(db.prepare("SELECT total FROM activity").get().total, 2);
  db.exec("INSERT INTO activity VALUES(date('now','-1 day'),9),('2001-01-01',15)");
  assert.equal((await get("/yesterday")).total, null);
  assert.equal((await get("/badge.json")).message, "below threshold");
  db.exec("UPDATE activity SET total=10 WHERE total=9");
  const {day, total} = await get("/yesterday");
  assert.equal(total, 10);
  assert.deepEqual(await get("/badge.json"), {
    schemaVersion: 1, label: "active installs · opt-in", message: "10 on " + day, color: "6a4cad",
  });
  await worker.scheduled(null, env);
  assert.equal(db.prepare("SELECT count(*) AS n FROM activity").get().n, 2);
  db.close();
});
