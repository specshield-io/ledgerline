import type { BrowserMonitoring, Meta } from "./api/client";

type LoadSentry = () => Promise<{ initSentry: (settings: BrowserMonitoring) => void }>;

/**
 * Turns on Sentry when the API says so (GET /api/v1/meta has a sentry DSN). The Sentry SDK is a separate chunk,
 * downloaded only then. Never throws: error reporting must not break the console.
 */
export async function startMonitoring(
  fetchMeta: () => Promise<Meta> = defaultFetchMeta,
  loadSentry: LoadSentry = () => import("./sentry"),
): Promise<boolean> {
  try {
    const meta = await fetchMeta();
    if (!meta.sentry?.dsn) return false;
    const { initSentry } = await loadSentry();
    initSentry(meta.sentry);
    return true;
  } catch {
    return false;
  }
}

async function defaultFetchMeta(): Promise<Meta> {
  const response = await fetch("/api/v1/meta", { headers: { Accept: "application/json" } });
  if (!response.ok) throw new Error(`meta ${response.status}`);
  return (await response.json()) as Meta;
}
