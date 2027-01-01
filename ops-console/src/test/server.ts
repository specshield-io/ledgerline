import { http, HttpResponse } from "msw";
import { setupServer } from "msw/node";
import {
  BREAKS,
  INVARIANTS,
  ORDERS,
  RECON_REPORT,
  TRIAL_BALANCE,
  breakDetail,
  reconRun,
  reconRunSummary,
} from "./fixtures";

/** Handlers every rendered App needs; tests add or override the ones they are about. */
export const defaultHandlers = [
  http.get("*/api/v1/meta", () =>
    HttpResponse.json({ demo: true, dataResetsAt: "03:00 UTC", version: "test", gitSha: "test" }),
  ),
  http.get("*/api/v1/stats", () =>
    HttpResponse.json({
      received: 12,
      applied: 8,
      duplicatesBlocked: 4,
      signaturesRejected: 1,
      outboxPending: 2,
      outboxDead: 0,
      countingSince: new Date().toISOString(),
    }),
  ),
  http.get("*/api/v1/orders", ({ request }) => {
    const status = new URL(request.url).searchParams.get("status");
    const items = status ? ORDERS.filter((o) => o.status === status) : ORDERS;
    return HttpResponse.json({ items, page: 0, size: 100, totalElements: items.length, totalPages: 1 });
  }),
  // Reconciliation: one completed synthetic run with two breaks.
  http.get("*/api/v1/recon/runs", () => HttpResponse.json([reconRunSummary()])),
  http.get("*/api/v1/recon/runs/:id", ({ params }) => HttpResponse.json(reconRun({ id: String(params.id) }))),
  http.get("*/api/v1/recon/runs/:id/breaks", ({ request }) => {
    const query = new URL(request.url).searchParams;
    const items = BREAKS.filter(
      (b) =>
        (!query.get("status") || b.status === query.get("status")) &&
        (!query.get("type") || b.breakType === query.get("type")) &&
        (!query.get("layer") || b.layer === query.get("layer")),
    );
    return HttpResponse.json(items);
  }),
  http.get("*/api/v1/recon/runs/:id/report", () => HttpResponse.json(RECON_REPORT)),
  http.get("*/api/v1/recon/breaks/:id", ({ params }) =>
    HttpResponse.json(breakDetail({ id: Number(params.id) })),
  ),
  http.get("*/api/v1/ledger/invariants", () => HttpResponse.json(INVARIANTS)),
  http.get("*/api/v1/ledger/trial-balance", () => HttpResponse.json(TRIAL_BALANCE)),
];

export const server = setupServer(...defaultHandlers);
