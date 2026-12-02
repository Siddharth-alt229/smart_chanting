import type { LoginUserSummary } from "../types/contracts";

export interface AuthState {
  accessToken: string | null;
  expiresAtMs: number | null;
  user: LoginUserSummary | null;
}

type Listener = (state: AuthState) => void;

class MemoryAuthStore {
  private state: AuthState = {
    accessToken: null,
    expiresAtMs: null,
    user: null,
  };

  private inFlightRefresh: Promise<string | null> | null = null;
  private listeners = new Set<Listener>();

  public getState(): AuthState {
    return this.state;
  }

  public getAccessToken(): string | null {
    return this.state.accessToken;
  }

  public getUserId(): string | null {
    return this.state.user?.id ?? null;
  }

  public subscribe(listener: Listener): () => void {
    this.listeners.add(listener);
    return () => {
      this.listeners.delete(listener);
    };
  }

  private emit(): void {
    for (const listener of this.listeners) {
      listener(this.state);
    }
  }

  public setSession(accessToken: string, expiresInSeconds: number, user?: LoginUserSummary): void {
    this.state = {
      accessToken,
      expiresAtMs: Date.now() + Math.max(0, expiresInSeconds) * 1000,
      user: user ?? this.state.user,
    };
    this.emit();
  }

  public setAccessToken(accessToken: string, expiresInSeconds: number): void {
    this.state = {
      ...this.state,
      accessToken,
      expiresAtMs: Date.now() + Math.max(0, expiresInSeconds) * 1000,
    };
    this.emit();
  }

  public setUser(user: LoginUserSummary | null): void {
    this.state = {
      ...this.state,
      user,
    };
    this.emit();
  }

  public clear(): void {
    this.state = {
      accessToken: null,
      expiresAtMs: null,
      user: null,
    };
    this.emit();
  }

  public async runSharedRefresh(refreshFn: () => Promise<string | null>): Promise<string | null> {
    if (this.inFlightRefresh) {
      return this.inFlightRefresh;
    }

    const runRefresh = async (): Promise<string | null> => {
      // Web Locks are shared by same-origin tabs. The lock remains held until
      // the refresh request finishes and the browser has processed Set-Cookie.
      // A waiting tab therefore sends its refresh request with the rotated cookie,
      // rather than replaying the previous one.
      if (
        typeof navigator !== "undefined" &&
        navigator.locks &&
        typeof navigator.locks.request === "function"
      ) {
        return navigator.locks.request(
          "smart-chanting-auth-refresh",
          { mode: "exclusive" },
          refreshFn,
        );
      }

      // Older browsers retain the original per-tab coordination. The application
      // should target browsers supporting the Web Locks API for cross-tab safety.
      return refreshFn();
    };

    this.inFlightRefresh = runRefresh().finally(() => {
      this.inFlightRefresh = null;
    });

    return this.inFlightRefresh;
  }
}

export const authStore = new MemoryAuthStore();