import { ApiError } from "../../api/client";

/** Toast text for a failed break or sign-off action: the problem detail when the API sent one. */
export function actionError(title: string, error: unknown) {
  return {
    variant: "error" as const,
    title,
    description:
      error instanceof ApiError
        ? (error.detail ?? error.title)
        : "The API is not reachable. Try again in a moment.",
  };
}
