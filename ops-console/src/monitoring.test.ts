import { describe, expect, it, vi } from "vitest";
import type { Meta } from "./api/client";
import { startMonitoring } from "./monitoring";
import { scrub } from "./sentry";

const meta = (sentry: Meta["sentry"]): Meta => ({
  demo: true,
  dataResetsAt: "03:00 UTC",
  version: "0.1.0",
  gitSha: "abc123",
  sentry,
});

describe("startMonitoring", () => {
  it("does not load the Sentry SDK when the API has no DSN", async () => {
    const load = vi.fn();
    await expect(startMonitoring(async () => meta(null), load)).resolves.toBe(false);
    expect(load).not.toHaveBeenCalled();
  });

  it("starts Sentry with the environment and the build's git SHA as release", async () => {
    const initSentry = vi.fn();
    const settings = { dsn: "https://k@o1.ingest.sentry.io/2", environment: "production", release: "abc123" };
    await expect(
      startMonitoring(
        async () => meta(settings),
        async () => ({ initSentry }),
      ),
    ).resolves.toBe(true);
    expect(initSentry).toHaveBeenCalledWith(settings);
  });

  it("never throws when the API is down", async () => {
    await expect(
      startMonitoring(async () => {
        throw new Error("offline");
      }),
    ).resolves.toBe(false);
  });
});

describe("scrub", () => {
  it("removes the user, credentials, cookies and client addresses", () => {
    const event = scrub({
      type: undefined,
      user: { ip_address: "203.0.113.7" },
      request: {
        url: "https://ledgerline.labs.example/outbox",
        cookies: { session: "x" },
        headers: {
          Authorization: "Basic c2VjcmV0",
          "X-Forwarded-For": "203.0.113.7",
          Accept: "application/json",
        },
      },
    });
    expect(event.user).toBeUndefined();
    expect(event.request?.cookies).toBeUndefined();
    expect(event.request?.headers).toEqual({ Accept: "application/json" });
  });
});
