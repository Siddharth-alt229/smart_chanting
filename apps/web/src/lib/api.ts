import { ApiError, toApiError } from "./apiErrors";
import { authStore } from "./authStore";
import type { RefreshResponse } from "../types/contracts";

const configuredOrigin = (import.meta.env.VITE_API_ORIGIN as string | undefined)?.trim() ?? "";
const normalizedOrigin = configuredOrigin.replace(/\/+$/, "");
export const API_BASE = normalizedOrigin ? `${normalizedOrigin}/api/v1` : "/api/v1";

type UnauthorizedHandler = () => void;
let onSessionInvalidated: UnauthorizedHandler | null = null;

export function setSessionInvalidatedHandler(handler: UnauthorizedHandler | null): void {
  onSessionInvalidated = handler;
}

async function performRawRefresh(): Promise<string | null> {
  try {
    const response = await fetch(`${API_BASE}/auth/refresh`, {
      method: "POST",
      headers: {
        "Content-Type": "application/json",
      },
      credentials: "include",
    });

    const body = response.status === 204 ? undefined : await response.json().catch(() => undefined);

    if (!response.ok) {
      authStore.clear();
      return null;
    }

    const data = body as RefreshResponse | undefined;
    if (!data?.access_token) {
      authStore.clear();
      return null;
    }

    authStore.setAccessToken(data.access_token, typeof data.expires_in === "number" ? data.expires_in : 900);
    return data.access_token;
  } catch {
    authStore.clear();
    return null;
  }
}

export async function refreshSession(): Promise<string | null> {
  return authStore.runSharedRefresh(performRawRefresh);
}

interface RequestOptions extends RequestInit {
  skipAuth?: boolean;
  skipRetry?: boolean;
  suppressUnauthorizedRedirect?: boolean;
}

export async function api<T>(path: string, init: RequestOptions = {}): Promise<T> {
  const {
    skipAuth = false,
    skipRetry = false,
    suppressUnauthorizedRedirect = false,
    ...fetchInit
  } = init;
  const headers = new Headers(fetchInit.headers);

  if (fetchInit.body !== undefined && fetchInit.body !== null && !headers.has("Content-Type")) {
    headers.set("Content-Type", "application/json");
  }

  if (!skipAuth) {
    const token = authStore.getAccessToken();
    if (token && !headers.has("Authorization")) {
      headers.set("Authorization", `Bearer ${token}`);
    }
  }

  let response: Response;
  try {
    response = await fetch(`${API_BASE}${path}`, {
      ...fetchInit,
      headers,
      credentials: "include",
    });
  } catch {
    throw new ApiError(
      0,
      "NETWORK_ERROR",
      "Unable to connect. Check your internet connection and try again.",
    );
  }

  const body = response.status === 204 ? undefined : await response.json().catch(() => undefined);

  if (response.ok) {
    return body as T;
  }

  const apiErr = toApiError(response.status, body);

  if (
    !skipAuth &&
    !skipRetry &&
    response.status === 401 &&
    apiErr.code === "TOKEN_EXPIRED"
  ) {
    const refreshedToken = await refreshSession();
    if (refreshedToken) {
      const retryHeaders = new Headers(fetchInit.headers);
      if (fetchInit.body !== undefined && fetchInit.body !== null && !retryHeaders.has("Content-Type")) {
        retryHeaders.set("Content-Type", "application/json");
      }
      retryHeaders.set("Authorization", `Bearer ${refreshedToken}`);

      let retryResponse: Response;
      try {
        retryResponse = await fetch(`${API_BASE}${path}`, {
          ...fetchInit,
          headers: retryHeaders,
          credentials: "include",
        });
      } catch {
        throw new ApiError(
          0,
          "NETWORK_ERROR",
          "Unable to connect. Check your internet connection and try again.",
        );
      }

      const retryBody =
        retryResponse.status === 204 ? undefined : await retryResponse.json().catch(() => undefined);

      if (retryResponse.ok) {
        return retryBody as T;
      }

      const retryErr = toApiError(retryResponse.status, retryBody);
      if (!suppressUnauthorizedRedirect && retryResponse.status === 401 && retryErr.code !== "TOKEN_EXPIRED") {
        authStore.clear();
        onSessionInvalidated?.();
      }
      throw retryErr;
    }

    if (!suppressUnauthorizedRedirect) {
      authStore.clear();
      onSessionInvalidated?.();
    }
    throw apiErr;
  }

  if (!skipAuth && !suppressUnauthorizedRedirect && response.status === 401 && apiErr.code === "UNAUTHENTICATED") {
    authStore.clear();
    onSessionInvalidated?.();
  }

  throw apiErr;
}