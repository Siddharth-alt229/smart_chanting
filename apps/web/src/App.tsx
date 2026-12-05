import React from "react";
import { BrowserRouter, Navigate, Route, Routes } from "react-router-dom";
import { AuthProvider } from "./features/auth/AuthContext";
import { ProtectedRoute } from "./components/ProtectedRoute";
import { AppShell } from "./components/AppShell";
import { LoginPage } from "./routes/LoginPage";
import { RegisterPage } from "./routes/RegisterPage";
import { ProfilePage } from "./routes/ProfilePage";
import { SessionsPage } from "./routes/SessionsPage";
import { DevicesPage } from "./routes/DevicesPage";
import { DevicePage } from "./routes/DevicePage";
import { InvitesPage } from "./routes/InvitesPage";
import { TrackLibraryPage } from "./features/tracks/TrackLibraryPage";

export const App: React.FC = () => {
  return (
    <AuthProvider>
      <BrowserRouter>
        <Routes>
          <Route path="/login" element={<LoginPage />} />
          <Route path="/register" element={<RegisterPage />} />

          <Route
            path="/"
            element={
              <ProtectedRoute>
                <AppShell />
              </ProtectedRoute>
            }
          >
            <Route index element={<Navigate to="/devices" replace />} />
            <Route path="devices" element={<DevicesPage />} />
            <Route path="devices/:id" element={<DevicePage />} />
            <Route path="devices/:id/tracks" element={<TrackLibraryPage />} />
            <Route path="invites" element={<InvitesPage />} />
            <Route path="profile" element={<ProfilePage />} />
            <Route path="sessions" element={<SessionsPage />} />
          </Route>

          <Route path="*" element={<Navigate to="/devices" replace />} />
        </Routes>
      </BrowserRouter>
    </AuthProvider>
  );
};