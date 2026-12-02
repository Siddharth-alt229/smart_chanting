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
    this.inFlightRefresh = refreshFn().finally(() => {
      this.inFlightRefresh = null;
    });
    return this.inFlightRefresh;
  }
}

export const authStore = new MemoryAuthStore();