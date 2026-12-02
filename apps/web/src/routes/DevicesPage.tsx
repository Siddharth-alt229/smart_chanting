import React, { useCallback, useEffect, useState } from "react";
import { Link } from "react-router-dom";
import { api } from "../lib/api";
import { ErrorMessage } from "../components/ErrorMessage";
import { LoadingState } from "../components/LoadingState";
import type { LinkedDeviceDTO, LinkedDevicesResponse } from "../types/contracts";

export const DevicesPage: React.FC = () => {
  const [devices, setDevices] = useState<LinkedDeviceDTO[]>([]);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<unknown>(null);

  const loadDevices = useCallback(async () => {
    setLoading(true);
    setError(null);
    try {
      const data = await api<LinkedDevicesResponse>("/me/devices");
      const list = Array.isArray(data.devices) ? data.devices : [];
      setDevices(list.filter((d) => !d.deleted_at));
    } catch (err) {
      setError(err);
    } finally {
      setLoading(false);
    }
  }, []);

  useEffect(() => {
    void loadDevices();
  }, [loadDevices]);

  if (loading) {
    return <LoadingState label="Loading linked devices..." />;
  }

  return (
    <section className="sc-section">
      <div className="sc-section-header">
        <div>
          <h1>Linked Devices</h1>
          <p className="sc-muted">
            Devices linked to your account. New devices are registered on first-time tablet login.
          </p>
        </div>
        <button type="button" className="sc-btn sc-btn-secondary" onClick={() => void loadDevices()}>
          Refresh
        </button>
      </div>

      <ErrorMessage error={error} />

      {devices.length === 0 ? (
        <div className="sc-card sc-empty">
          No linked devices found for your account. Accept an incoming invitation or log in on a
          tablet device to get started.
        </div>
      ) : (
        <div className="sc-grid">
          {devices.map((device) => (
            <article key={device.device_ID} className="sc-card sc-device-card">
              <div className="sc-device-card-top">
                <h2>{device.device_name || device.device_ID}</h2>
                <span className="sc-badge">{device.role}</span>
              </div>
              <p className="sc-muted">
                Device ID: <code>{device.device_ID}</code>
              </p>
              <div className="sc-actions-row">
                <Link
                  to={`/devices/${encodeURIComponent(device.device_ID)}`}
                  className="sc-btn sc-btn-primary sc-btn-sm"
                >
                  Manage device
                </Link>
              </div>
            </article>
          ))}
        </div>
      )}
    </section>
  );
};