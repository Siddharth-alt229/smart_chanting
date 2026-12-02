import React, { createContext, useCallback, useContext, useEffect, useState } from "react";
import { api, refreshSession, setSessionInvalidatedHandler } from "../../lib/api";
import { authStore } from "../../lib/authStore";
import type { LoginResponse, LoginUserSummary, UserPublicDTO } from "../../types/contracts";
import type { AuthState } from "../../lib/authStore"; // or "../../lib/authStore" depending on your extension style

interface AuthContextValue {
  isBootstrapping: boolean;
  isAuthenticated: boolean;
  accessToken: string | null;
  user: LoginUserSummary | null;
  login: (identifier: string, password: string) => Promise<void>;
  logout: () => Promise<{ remoteRevoked: boolean; warning?: string }>;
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
          // If /me fails during bootstrap, ProtectedRoute or API calls will surface auth state cleanly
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

  const login = useCallback(async (identifier: string, password: string) => {
    // Password is never trimmed, lowercased, or transformed
    const res = await api<LoginResponse>("/auth/login", {
      method: "POST",
      skipAuth: true,
      body: JSON.stringify({
        identifier: identifier.trim(),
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

  const logout = useCallback(async () => {
    try {
      await api<unknown>("/auth/logout", {
        method: "POST",
        skipRetry: true,
      });
      authStore.clear();
      return { remoteRevoked: true };
    } catch {
      authStore.clear();
      return {
        remoteRevoked: false,
        warning:
          "Local session state was cleared, but the server did not confirm remote session revocation.",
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