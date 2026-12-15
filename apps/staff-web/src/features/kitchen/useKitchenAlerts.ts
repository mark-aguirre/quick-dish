"use client";

import { useCallback, useEffect, useRef, useState, useSyncExternalStore } from "react";
import { prefsSnapshot, serverPrefsSnapshot, subscribePrefs, writePrefs } from "./kitchen-prefs";

/**
 * Every kitchen alert that is not a rendered ticket: the chime for an arrival, a distinct descending tone for
 * a cancelled or refunded order, the per-device sound preference and volume, and the count of unseen arrivals
 * that the document title carries to a cook who switched tabs.
 *
 * Sound is never assumed to work. Chrome and Safari suspend an AudioContext created without a user gesture, so
 * a stored "sound on" is a promise the browser has not yet allowed us to keep: until a gesture resumes the
 * context the state is `blocked` and the board offers "Enable sound". A silent kitchen that believes it is
 * being alerted is the worst failure this feature can have, so the honest state is always the one on screen.
 */

/** Whether a chime can actually be heard right now. */
export type AlertAudioState = "ready" | "blocked" | "unsupported";

interface Note {
  /** Hertz. */
  frequency: number;
  /** Seconds after the chime starts. */
  at: number;
  /** Seconds the note sounds for. */
  duration: number;
}

/** Two rising notes: a cook reads this as "make this". */
const NEW_ORDER_CHIME: readonly Note[] = [
  { frequency: 880, at: 0, duration: 0.12 },
  { frequency: 1320, at: 0.14, duration: 0.12 },
];

/** Two falling notes, longer: a cook reads this as "stop making this". */
const CANCELLED_CHIME: readonly Note[] = [
  { frequency: 660, at: 0, duration: 0.2 },
  { frequency: 440, at: 0.22, duration: 0.3 },
];

export interface KitchenAlerts {
  sound: boolean;
  volume: number;
  audioState: AlertAudioState;
  /** Arrivals nobody has looked at yet; the board's badge and the document title read this. */
  newCount: number;
  toggleSound: () => Promise<void>;
  enableSound: () => Promise<void>;
  setVolume: (volume: number) => void;
  /** One chime and one badge increment for a whole snapshot batch, however many orders arrived. */
  alertArrivals: (count: number) => void;
  alertCancelled: () => void;
  clearNewCount: () => void;
}

export function useKitchenAlerts(): KitchenAlerts {
  const prefs = useSyncExternalStore(subscribePrefs, prefsSnapshot, serverPrefsSnapshot);
  const [audioState, setAudioState] = useState<AlertAudioState>("blocked");
  const [newCount, setNewCount] = useState(0);
  const audioContext = useRef<AudioContext | null>(null);
  const baseTitle = useRef("");
  const sound = prefs.sound;

  useEffect(() => {
    baseTitle.current = document.title;
    return () => { document.title = baseTitle.current; };
  }, []);

  useEffect(() => {
    document.title = newCount > 0 ? `(${newCount}) ${baseTitle.current}` : baseTitle.current;
  }, [newCount]);

  useEffect(() => () => {
    const context = audioContext.current;
    audioContext.current = null;
    if (context) void context.close().catch(() => undefined);
  }, []);

  const ensureAudio = useCallback(async () => {
    const AudioContextClass = window.AudioContext;
    if (!AudioContextClass) {
      setAudioState("unsupported");
      return false;
    }
    let context = audioContext.current;
    if (!context) {
      context = new AudioContextClass();
      audioContext.current = context;
    }
    try {
      if (context.state === "suspended") await context.resume();
      const running = context.state === "running";
      setAudioState(running ? "ready" : "blocked");
      return running;
    } catch {
      audioContext.current = null;
      await context.close().catch(() => undefined);
      setAudioState("blocked");
      return false;
    }
  }, []);

  const play = useCallback((notes: readonly Note[]) => {
    const context = audioContext.current;
    if (!context || context.state !== "running") return;
    const gain = context.createGain?.();
    const destination = gain ?? context.destination;
    if (gain) {
      gain.gain.value = prefsSnapshot().volume;
      gain.connect(context.destination);
    }
    for (const note of notes) {
      const oscillator = context.createOscillator();
      oscillator.frequency.value = note.frequency;
      oscillator.connect(destination);
      oscillator.start(context.currentTime + note.at);
      oscillator.stop(context.currentTime + note.at + note.duration);
    }
  }, []);

  const alertArrivals = useCallback((count: number) => {
    if (count <= 0) return;
    setNewCount((current) => current + count);
    if (prefsSnapshot().sound) play(NEW_ORDER_CHIME);
  }, [play]);

  const alertCancelled = useCallback(() => {
    if (prefsSnapshot().sound) play(CANCELLED_CHIME);
  }, [play]);

  const enableSound = useCallback(async () => {
    writePrefs({ sound: true });
    if (await ensureAudio()) play(NEW_ORDER_CHIME);
  }, [ensureAudio, play]);

  const toggleSound = useCallback(async () => {
    if (prefsSnapshot().sound) {
      writePrefs({ sound: false });
      const context = audioContext.current;
      audioContext.current = null;
      setAudioState(window.AudioContext ? "blocked" : "unsupported");
      if (context) await context.close().catch(() => undefined);
      return;
    }
    await enableSound();
  }, [enableSound]);

  const setVolume = useCallback((next: number) => {
    const clamped = Math.min(1, Math.max(0, next));
    writePrefs({ volume: clamped });
  }, []);

  const clearNewCount = useCallback(() => setNewCount(0), []);

  return {
    sound,
    volume: prefs.volume,
    audioState,
    newCount,
    toggleSound,
    enableSound,
    setVolume,
    alertArrivals,
    alertCancelled,
    clearNewCount,
  };
}
