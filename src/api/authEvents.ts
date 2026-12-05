/**
 * Leaf event bridge for HTTP 401 session-expiry notifications (#552).
 *
 * Kept separate from `client.ts` so `src/store/index.ts` can subscribe at
 * module init without coupling to `@/api/client` (and without breaking tests
 * that partially mock `@/api/client`).
 */

let onUnauthorizedHandler: (() => void) | null = null

/** Register a callback fired whenever a non-auth API call returns HTTP 401. */
export function setOnUnauthorized(handler: (() => void) | null): void {
  onUnauthorizedHandler = handler
}

/** Notify the registered handler if `status === 401` on a non-auth endpoint. */
export function notifyUnauthorizedIfNeeded(path: string, status: number): void {
  if (status === 401 && !path.startsWith('/api/v1/auth/')) {
    onUnauthorizedHandler?.()
  }
}
