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

Only the first recorded play of a UTC day after opt-in may trigger an empty POST.
Use an isolated client with no cookies, credentials, song metadata or installation identifiers.
Never request activity from the README or on app launch. Consent stays on this device.
A failed attempt counts against the local daily limit. Opting out prevents future reports.
Past contributions cannot be singled out in a total.

Run `python scripts/activity.py` from a private writable directory under a service supervisor.
Proxy only POST /active and GET /yesterday to 127.0.0.1:8042 through a dedicated HTTPS origin.
Disable request logs, tracing, IP retention and database backups throughout the deployment.
Limit request sizes and timeouts at the proxy. Review hosting privacy settings before enabling.
The collector stores daily totals in SQLite and drops rows older than yesterday on the next request.
GitHub stats history retains public aggregates. Counts below ten are withheld.
This public endpoint cannot authenticate individuals or prevent inflated counts.

Set the repository Actions variable `CLIBEATS_USAGE_URL` to the HTTPS origin without a path or
trailing slash before building a release. Use the same environment variable for local builds.
Run Download stats to initialize the README badge. Leave the variable unset to build without
reporting. Removing the variable does not change existing APKs, so retire the endpoint too
if collection ends.
