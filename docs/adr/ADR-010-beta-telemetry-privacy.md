# ADR-010: Beta Telemetry & Privacy Architecture

**Date:** 2026-08-06
**Status:** Accepted
**Phase:** 10 — Beta Validation & Telemetry

## Context

CLIBeats requires structured telemetry logging and crash reporting (`REQ-ENG-10`) without compromising user privacy or leaking bearer tokens and PII.

## Decision

### 1. Privacy-First Abstraction Layer
- `TelemetryTracker` interface logs structured `AnalyticsEvent` payloads without sensitive fields.
- `CrashReporter` interface wraps error reporting with regex-based redaction of auth tokens (`Bearer ...`).

### 2. Beta Build Readiness
- ProGuard rules and release configurations enabled for beta distribution readiness.

## Consequences

### Positive
- Keep personal data and credentials out of logs.
- High observability across playback and search events.

## Optional daily activity (3.1)

Settings → Account offers an off-by-default switch. When a track starts playing after consent,
the app sends at most one empty HTTPS POST to /active per UTC day. The isolated client has
no account cookies or identifiers. A failed attempt consumes the daily allowance. Opting out
stops future reports. The aggregate cannot be used to remove an individual contribution.

The [Worker](../../collector/worker.js) never reads IP headers, sets cookies or logs requests.
Cloudflare processes network addresses to serve HTTPS. Workers observability is disabled.
D1 stores only the UTC date and total. At 00:05 UTC the scheduled handler prunes rows older
than yesterday. Cloudflare [Time Travel](https://developers.cloudflare.com/d1/reference/time-travel/)
may retain earlier aggregate database states. No request-level data is in that database.

GET /yesterday returns yesterday’s date and a total, or null below ten. GET /badge.json
presents the same data for Shields. These public counts estimate participating installations.
The API intentionally cannot distinguish automated requests, reinstalls or multiple devices.

For deployment, run `npm ci` inside `collector/` with Node 22, then
`npx wrangler d1 execute clibeats-activity --remote --file schema.sql` and `npx wrangler deploy`.
Keep request logs and tracing disabled. The default origin is https://clibeats-activity.clibeats-activity.workers.dev.
Override CLIBEATS_USAGE_URL with an HTTPS origin in local builds or the repository Actions
variable for a release. Set it to an empty string locally to disable reporting at build time.
Previously distributed builds retain their origin.
