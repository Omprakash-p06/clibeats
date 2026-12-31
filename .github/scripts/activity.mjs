import { writeFile } from "node:fs/promises";

const origin = process.env.CLIBEATS_USAGE_URL;
let message = "off";
if (origin) {
  message = "unavailable";
  try {
    if (!/^https:\/\/[A-Za-z0-9.-]+$/.test(origin)) throw new Error();
    const response = await fetch(origin + "/yesterday", {
      redirect: "error", signal: AbortSignal.timeout(5000)
    });
    if (!response.ok) throw new Error();
    const {day, total} = await response.json();
    if (day === new Date(Date.now() - 86400000).toISOString().slice(0, 10)) {
      if (total === null) message = "below threshold";
      else if (Number.isSafeInteger(total) && total >= 10) message = String(total) + " on " + day;
    }
  } catch {
    console.warn("Daily aggregate unavailable");
  }
}
await writeFile("stats-out/activity-badge.json", JSON.stringify({
  schemaVersion: 1, label: "active installs · opt-in", message, color: "6a4cad"
}) + "\n");
