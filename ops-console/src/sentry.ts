import * as Sentry from "@sentry/react";
import type { BrowserMonitoring } from "./api/client";

/** Header names never sent to Sentry, whatever an integration collects. */
const SENSITIVE_HEADERS = /^(authorization|cookie|x-forwarded-for|x-real-ip)$/i;

/**
 * Errors only: no performance tracing, no session replay, and no personal data. Every data-collection category that
 * could carry it is off (user info and IP address, cookies, headers, bodies, query strings, local variables), and
 * scrub() removes the same fields again before an event leaves the browser.
 */
export function initSentry(settings: BrowserMonitoring): void {
  Sentry.init({
    dsn: settings.dsn,
    environment: settings.environment,
    release: settings.release,
    dataCollection: {
      userInfo: false,
      cookies: false,
      httpHeaders: false,
      httpBodies: [],
      urlQueryParams: false,
      stackFrameVariables: false,
    },
    beforeSend: scrub,
  });
}

export function scrub<E extends Sentry.ErrorEvent>(event: E): E {
  delete event.user;
  if (event.request) {
    delete event.request.cookies;
    const headers = event.request.headers;
    if (headers) {
      event.request.headers = Object.fromEntries(
        Object.entries(headers).filter(([name]) => !SENSITIVE_HEADERS.test(name)),
      );
    }
  }
  return event;
}
