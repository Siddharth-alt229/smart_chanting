import React, { createContext, useCallback, useContext, useEffect, useState } from "react";
import { api, refreshSession, setSessionInvalidatedHandler } from "../../lib/api";
import { ApiError } from "../../lib/apiErrors";
import { type AuthState, authStore } from "../../lib/authStore";
import type { LoginResponse, LoginUserSummary, UserPublicDTO } from "../../types/contracts";

interface LogoutOutcome {
  endpointCompleted: boolean;
  warning?: string;
}

interface AuthContextValue {
  isBootstrapping: boolean;
  isAuthenticated: boolean;
  accessToken: string | null;
  user: LoginUserSummary | null;
  login: (username: string, password: string) => Promise<void>;
  logout: () => Promise<LogoutOutcome>;
  refreshProfileSummary: (profile: UserPublicDTO) => void;
  forceLoggedOut: () => void;
}

const AuthContext = createContext<AuthContextValue | null>(null);

export const AuthProvider: React.FC<{ children: React.ReactNode }> = ({ children }) => {
  const [isBootstrapping, setIsBootstrapping] = useState(true);
  const [snapshot, setSnapshot] = useState(() => authStore.getState());

  useEffect(() => {
    return authStore.subscribe((next: AuthState) => {
      setSnapshot({ ...next });
    });
  }, []);

  const forceLoggedOut = useCallback(() => {
    authStore.clear();
  }, []);

  useEffect(() => {
    setSessionInvalidatedHandler(() => {
      authStore.clear();
    });
    return () => {
      setSessionInvalidatedHandler(null);
    };
  }, []);

  useEffect(() => {
    let active = true;
    (async () => {
      const token = await refreshSession();
      if (!active) return;
      if (token && !authStore.getState().user) {
        try {
          const me = await api<UserPublicDTO>("/me", { skipRetry: true });
          if (!active) return;
          authStore.setUser({
            id: me.id,
            first_name: me.first_name,
            last_name: me.last_name,
            username: me.username,
            email: me.email,
          });
        } catch {
          // Handled cleanly by subsequent protected calls
        }
      }
      if (active) {
        setIsBootstrapping(false);
      }
    })();
    return () => {
      active = false;
    };
  }, []);

  const login = useCallback(async (username: string, password: string) => {
    // Request key remains "identifier", containing username only; password is sent unmodified.
    const res = await api<LoginResponse>("/auth/login", {
      method: "POST",
      skipAuth: true,
      body: JSON.stringify({
        identifier: username.trim().toLowerCase(),
        password,
        client: "web",
      }),
    });

    authStore.setSession(
      res.access_token,
      typeof res.expires_in === "number" ? res.expires_in : 900,
      res.user,
    );
  }, []);

  const logout = useCallback(async (): Promise<LogoutOutcome> => {
    try {
      // Send credentials ("include" for HttpOnly sc_refresh_token cookie) + current Bearer token if present.
      // Do not pre-refresh, do not retry on 401/TOKEN_EXPIRED, and suppress global redirect during logout.
      await api<unknown>("/auth/logout", {
        method: "POST",
        skipRetry: true,
        suppressUnauthorizedRedirect: true,
      });
      authStore.clear();
      return { endpointCompleted: true };
    } catch (err) {
      authStore.clear();
      if (err instanceof ApiError && err.code === "NETWORK_ERROR") {
        return {
          endpointCompleted: false,
          warning:
            "Signed out on this browser, but we could not reach the server to confirm remote session revocation.",
        };
      }
      return {
        endpointCompleted: false,
        warning:
          "Signed out on this browser, but the server did not confirm session revocation.",
      };
    }
  }, []);

  const refreshProfileSummary = useCallback((profile: UserPublicDTO) => {
    authStore.setUser({
      id: profile.id,
      first_name: profile.first_name,
      last_name: profile.last_name,
      username: profile.username,
      email: profile.email,
    });
  }, []);

  return (
    <AuthContext.Provider
      value={{
        isBootstrapping,
        isAuthenticated: Boolean(snapshot.accessToken),
        accessToken: snapshot.accessToken,
        user: snapshot.user,
        login,
        logout,
        refreshProfileSummary,
        forceLoggedOut,
      }}
    >
      {children}
    </AuthContext.Provider>
  );
};

export function useAuth(): AuthContextValue {
  const ctx = useContext(AuthContext);
  if (!ctx) {
    throw new Error("useAuth must be used within AuthProvider");
  }
  return ctx;
}