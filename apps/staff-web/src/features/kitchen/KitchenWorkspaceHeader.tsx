import { Bell, Maximize, Minimize, Volume2, VolumeX } from "lucide-react";
import type { KitchenConnection } from "./useKitchenEvents";

interface KitchenWorkspaceHeaderProps {
  connection: KitchenConnection;
  updatedLabel: string;
  soundEnabled: boolean;
  fullscreen: boolean;
  onToggleSound: () => void;
  onToggleFullscreen: () => void;
  onJumpToNew: () => void;
}

function connectionCopy(connection: KitchenConnection, updatedLabel: string) {
  switch (connection) {
    case "connected":
      return { label: `Live · ${updatedLabel}`, tone: "live" };
    case "reconnecting":
      return { label: `Reconnecting · ${updatedLabel}`, tone: "reconnecting" };
    case "offline":
      return { label: `Offline · ${updatedLabel}`, tone: "offline" };
    default:
      return { label: "Connecting to kitchen updates...", tone: "connecting" };
  }
}

export function KitchenWorkspaceHeader({
  connection,
  updatedLabel,
  soundEnabled,
  fullscreen,
  onToggleSound,
  onToggleFullscreen,
  onJumpToNew,
}: KitchenWorkspaceHeaderProps) {
  const status = connectionCopy(connection, updatedLabel);
  return (
    <header className="qk-header">
      <div className="qk-header__copy">
        <h1 id="kitchen-heading" className="qd-title-accent">Your kitchen</h1>
        <p>Fresh orders. Smooth service.</p>
      </div>
      <div className="qk-header__tools" aria-label="Kitchen display controls">
        <p className={`qk-live qk-live--${status.tone}`} role="status" aria-live="polite">
          <span aria-hidden="true" />
          {status.label}
        </p>
        <button className="qk-icon-button" type="button" onClick={onJumpToNew} aria-label="Jump to new orders" title="Jump to new orders">
          <Bell aria-hidden="true" />
        </button>
        <button className="qk-tool-button" type="button" aria-pressed={soundEnabled} onClick={onToggleSound}>
          {soundEnabled ? <Volume2 aria-hidden="true" /> : <VolumeX aria-hidden="true" />}
          <span>{soundEnabled ? "Sound on" : "Sound off"}</span>
        </button>
        <button className="qk-icon-button" type="button" onClick={onToggleFullscreen} aria-label={fullscreen ? "Exit full screen" : "Enter full screen"} title={fullscreen ? "Exit full screen" : "Enter full screen"}>
          {fullscreen ? <Minimize aria-hidden="true" /> : <Maximize aria-hidden="true" />}
        </button>
      </div>
    </header>
  );
}
