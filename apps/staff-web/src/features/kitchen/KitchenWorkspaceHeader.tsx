import { useState } from "react";
import { Bell, BellOff, Maximize, Minimize, Settings, Volume2, VolumeX, X } from "lucide-react";
import { AccessibleDialog } from "../shared/AccessibleDialog";
import { ALL_STATIONS, DEFAULT_STATION, PAPER_SIZES, type PaperSize, type StationFilter } from "./kitchen-prefs";
import type { KitchenStation } from "./kitchen-schema";
import { boardOptionLabel } from "./kitchen-view";
import type { AlertAudioState } from "./useKitchenAlerts";
import type { KitchenConnection } from "./useKitchenEvents";

interface KitchenWorkspaceHeaderProps {
  connection: KitchenConnection;
  updatedLabel: string;
  soundEnabled: boolean;
  audioState: AlertAudioState;
  volume: number;
  fullscreen: boolean;
  /** The stations a device can be set to. A restaurant with none sees no board picker. */
  boards: readonly KitchenStation[];
  stationId: StationFilter;
  paper: PaperSize;
  autoPrint: boolean;
  onToggleSound: () => void;
  onEnableSound: () => void;
  onVolumeChange: (volume: number) => void;
  onToggleFullscreen: () => void;
  onStationChange: (stationId: StationFilter) => void;
  onPaperChange: (paper: PaperSize) => void;
  onAutoPrintChange: (autoPrint: boolean) => void;
  onJumpToNew: () => void;
}

const paperLabels: Readonly<Record<PaperSize, string>> = {
  "58mm": "58 mm roll",
  "80mm": "80 mm roll",
  a4: "A4 sheet",
};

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

/**
 * The board's own controls. The muted chip is deliberately not worded "Sound off": the toggle beside it
 * already reads that, and two neighbours saying the same words tell a cook nothing about which one to press.
 * "Alerts muted" is the state the cook chose; "Alerts blocked" is the one the browser imposed, and it needs a
 * different fix, so it gets a different word and the "Enable sound" button.
 */
export function KitchenWorkspaceHeader({
  connection,
  updatedLabel,
  soundEnabled,
  audioState,
  volume,
  fullscreen,
  boards,
  stationId,
  paper,
  autoPrint,
  onToggleSound,
  onEnableSound,
  onVolumeChange,
  onToggleFullscreen,
  onStationChange,
  onPaperChange,
  onAutoPrintChange,
  onJumpToNew,
}: KitchenWorkspaceHeaderProps) {
  const [settingsOpen, setSettingsOpen] = useState(false);
  const status = connectionCopy(connection, updatedLabel);
  const blocked = soundEnabled && audioState !== "ready";
  // A device set to one station is that station's screen, so its name is the heading a cook reads.
  const selectedBoard = boards.find((board) => board.id === stationId);
  return (
    <>
    <header className="qk-header">
      <div className="qk-header__copy">
        <h1 id="kitchen-heading" className="qd-title-accent">{selectedBoard ? selectedBoard.name : "Your kitchen"}</h1>
        <p>
          {selectedBoard
            ? selectedBoard.destination === "SEPARATE_BOARD"
              ? "Only this board's items appear here."
              : "Only this station's items appear here."
            : "Fresh orders. Smooth service."}
        </p>
      </div>
      <div className="qk-header__tools" aria-label="Kitchen display controls">
        <p className={`qk-live qk-live--${status.tone}`} role="status" aria-live="polite">
          <span aria-hidden="true" />
          {status.label}
        </p>
        {(!soundEnabled || blocked) && (
          <p className="qk-muted-chip" data-alert-state={blocked ? "blocked" : "muted"}>
            <BellOff aria-hidden="true" />
            <span>{blocked ? "Alerts blocked" : "Alerts muted"}</span>
          </p>
        )}
        <button className="qk-icon-button" type="button" onClick={onJumpToNew} aria-label="Jump to new orders" title="Jump to new orders">
          <Bell aria-hidden="true" />
        </button>
        <button className="qk-icon-button" type="button" onClick={() => setSettingsOpen(true)} aria-label="Kitchen settings" title="Kitchen settings" aria-haspopup="dialog">
          <Settings aria-hidden="true" />
        </button>
        <button className="qk-icon-button" type="button" onClick={onToggleFullscreen} aria-label={fullscreen ? "Exit full screen" : "Enter full screen"} title={fullscreen ? "Exit full screen" : "Enter full screen"}>
          {fullscreen ? <Minimize aria-hidden="true" /> : <Maximize aria-hidden="true" />}
        </button>
      </div>
    </header>
      {settingsOpen && (
        <AccessibleDialog labelledBy="qk-settings-title" className="qk-settings" onClose={() => setSettingsOpen(false)}>
          <div className="qk-settings__heading">
            <h2 id="qk-settings-title">Kitchen settings</h2>
            <button className="qk-icon-button" type="button" aria-label="Close kitchen settings" onClick={() => setSettingsOpen(false)}>
              <X aria-hidden="true" />
            </button>
          </div>
          <div className="qk-settings__body">
            {blocked && (
              <button className="qk-tool-button" type="button" onClick={onEnableSound}>
                <Volume2 aria-hidden="true" />
                <span>Enable sound</span>
              </button>
            )}
            <button className="qk-tool-button" type="button" aria-pressed={soundEnabled} onClick={onToggleSound}>
              {soundEnabled ? <Volume2 aria-hidden="true" /> : <VolumeX aria-hidden="true" />}
              <span>{soundEnabled ? "Sound on" : "Sound off"}</span>
            </button>
            <label className="qk-tool-field qk-tool-field--volume">
              <span>Volume</span>
              <input
                type="range"
                min="0"
                max="100"
                step="10"
                value={Math.round(volume * 100)}
                onChange={(event) => onVolumeChange(Number(event.target.value) / 100)}
              />
            </label>
            {boards.length > 0 && (
              <label className="qk-tool-field">
                <span>Board</span>
                <select value={stationId} onChange={(event) => onStationChange(event.target.value)}>
                  <option value={ALL_STATIONS}>All boards</option>
                  <option value={DEFAULT_STATION}>Kitchen board</option>
                  {boards.map((board) => (
                    <option key={board.id} value={board.id}>{boardOptionLabel(board)}</option>
                  ))}
                </select>
              </label>
            )}
            <label className="qk-tool-field">
              <span>Paper</span>
              <select value={paper} onChange={(event) => onPaperChange(event.target.value as PaperSize)}>
                {PAPER_SIZES.map((size) => (
                  <option key={size} value={size}>{paperLabels[size]}</option>
                ))}
              </select>
            </label>
            <label className="qk-tool-check">
              <input
                type="checkbox"
                checked={autoPrint}
                aria-describedby="qk-autoprint-hint"
                onChange={(event) => onAutoPrintChange(event.target.checked)}
              />
              <span>Auto-print new orders</span>
            </label>
            <span className="qk-tool-hint" id="qk-autoprint-hint">
              Your browser still shows its print dialog unless the device runs in kiosk printing mode.
            </span>
          </div>
        </AccessibleDialog>
      )}
    </>
  );
}
