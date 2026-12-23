"use client";

import { useCallback, useEffect, useState } from "react";
import { AdminApiError, DEMO_READ_ONLY_MESSAGE, adminRequest, isDemoReadOnly } from "../shared/admin-api";
import { orderingStateSchema, restaurantSettingsSchema } from "../shared/admin-schemas";
import { privacyNoticeStateSchema } from "../privacy/privacy-schema";
import { OpeningHoursEditor } from "./OpeningHoursEditor";
import { OrderingModeCard } from "./OrderingModeCard";
import { OrderingSwitchCard } from "./OrderingSwitchCard";
import { PaymentMethodsCard } from "./PaymentMethodsCard";
import { PrivacyCard } from "./PrivacyCard";
import { demoControlProps, useIsDemo } from "../shared/demo";
import { RestaurantProfileCard } from "./RestaurantProfileCard";
import { ServiceChargeCard } from "./ServiceChargeCard";
import { StationsCard } from "./StationsCard";
import { TaxSettingsCard } from "./TaxSettingsCard";
import {
  draftChanged,
  draftFromSettings,
  hoursError,
  nameError,
  normalizeNote,
  requestFromDraft,
  selectedMethods,
  privacyError,
  serviceChargeError,
  taxError,
  type PaymentMethod,
  type PrivacyDraft,
  type RestaurantSettings,
  type SettingsDraft,
  type TaxDraft,
} from "./settings-view";

type Notice = { tone: "status" | "alert"; text: string };

/** What the administrator reads when a save is refused. Backend wording is never shown. */
function saveFailureMessage(error: unknown): string {
  if (isDemoReadOnly(error)) return DEMO_READ_ONLY_MESSAGE;
  if (error instanceof AdminApiError) {
    // A period outside its bounds is refused by the database as well as by this form, so it has a code of its own.
    if (error.code === "retention-period-invalid") return "A retention period is outside the range the law allows. Check the highlighted field.";
    if (error.status === 400) return "Check the highlighted details and try again.";
    if (error.status === 403) return "Your account can't change these settings.";
    // The one 409 that is not a stale form: a table is mid-dinner, and switching the payment model under it
    // would strand a bill no screen can settle.
    if (error.code === "tab-mode-change-blocked") return "A table still has an open tab. Close every tab, then change the ordering mode.";
    if (error.status === 409) return "The settings changed while you were saving. Reload and try again.";
  }
  return "We couldn't save your settings. Try again.";
}

/**
 * The restaurant's own settings: its profile, its opening hours, the payment methods it offers, its tax
 * identity and the accepting-orders switch. The cards share one load and one save; the switch has its own
 * operations, so a form loaded minutes ago cannot resume ordering by being saved.
 */
export function SettingsWorkspace() {
  const [settings, setSettings] = useState<RestaurantSettings>();
  const [draft, setDraft] = useState<SettingsDraft>();
  const [note, setNote] = useState("");
  const [loadState, setLoadState] = useState<"loading" | "ready" | "error">("loading");
  const [busy, setBusy] = useState(false);
  // Every card already threads "busy" into its own fields, so one flag here makes the whole form read-only
  // for a demo session — no card has to learn about the demo, and a card added later is covered too.
  const isDemo = useIsDemo();
  const demo = demoControlProps(isDemo);
  const locked = busy || isDemo;
  const [publishing, setPublishing] = useState(false);
  const [notice, setNotice] = useState<Notice>();

  const apply = useCallback((loaded: RestaurantSettings) => {
    setSettings(loaded);
    setDraft(draftFromSettings(loaded));
    setNote(loaded.ordering.note ?? "");
  }, []);

  const load = useCallback(async (signal?: AbortSignal) => {
    try {
      const loaded = await adminRequest("/api/settings/current", restaurantSettingsSchema, { signal });
      if (signal?.aborted) return;
      apply(loaded);
      setLoadState("ready");
    } catch {
      if (!signal?.aborted) setLoadState("error");
    }
  }, [apply]);

  useEffect(() => {
    const controller = new AbortController();
    const timer = window.setTimeout(() => void load(controller.signal), 0);
    return () => { window.clearTimeout(timer); controller.abort(); };
  }, [load]);

  function updateDraft(change: Partial<SettingsDraft>) {
    setDraft((current) => (current ? { ...current, ...change } : current));
    setNotice(undefined);
  }

  async function save() {
    if (!draft || busy) return;
    const invalid = nameError(draft.name)
      ?? hoursError(draft.hours)
      ?? serviceChargeError(draft.serviceChargePercent)
      ?? taxError(draft.tax)
      ?? privacyError(draft.privacy)
      ?? (draft.paymentMethods !== null && draft.paymentMethods.length === 0 ? "Choose at least one payment method." : undefined);
    if (invalid) { setNotice({ tone: "alert", text: invalid }); return; }
    setBusy(true);
    try {
      const saved = await adminRequest("/api/settings/current", restaurantSettingsSchema, { method: "PUT", body: JSON.stringify(requestFromDraft(draft)) });
      apply(saved);
      setNotice({ tone: "status", text: "Settings saved." });
    } catch (error) {
      setNotice({ tone: "alert", text: saveFailureMessage(error) });
    } finally {
      setBusy(false);
    }
  }

  async function switchOrdering(action: "pause" | "resume") {
    if (busy) return;
    setBusy(true);
    try {
      const state = action === "pause"
        ? await adminRequest("/api/settings/ordering/pause", orderingStateSchema, { method: "POST", body: JSON.stringify({ note: normalizeNote(note) }) })
        : await adminRequest("/api/settings/ordering/resume", orderingStateSchema, { method: "POST" });
      setSettings((current) => (current ? { ...current, ordering: state } : current));
      setNote(state.note ?? "");
      setNotice({ tone: "status", text: action === "pause" ? "Ordering is paused. Diners can still browse your menu." : "Ordering is open again." });
    } catch {
      setNotice({ tone: "alert", text: action === "pause" ? "We couldn't pause ordering. Try again." : "We couldn't resume ordering. Try again." });
    } finally {
      setBusy(false);
    }
  }

  /**
   * Publishing the notice is its own operation, like the ordering switch: it records who published which
   * version, and a form loaded minutes ago must not publish by being saved.
   */
  async function publishNotice() {
    if (publishing) return;
    setPublishing(true);
    try {
      const published = await adminRequest("/api/privacy/notice/publish", privacyNoticeStateSchema, { method: "POST" });
      setSettings((current) => (current && current.privacy
        ? { ...current, privacy: { ...current.privacy, noticeVersion: published.publishedVersion, noticePublishedAt: published.publishedAt } }
        : current));
      setNotice({ tone: "status", text: "Your privacy notice is published. Diners see it at checkout." });
    } catch (error) {
      const unpublishable = error instanceof AdminApiError && error.code === "privacy-notice-unpublished";
      setNotice({
        tone: "alert",
        text: unpublishable
          ? "Add a Data Protection Officer name and email, save, then publish."
          : "We couldn't publish the notice. Try again.",
      });
    } finally {
      setPublishing(false);
    }
  }

  const dirty = draft !== undefined && settings !== undefined && draftChanged(draft, settings);

  return (
    <section className="qst-workspace" aria-labelledby="qst-heading">
      <header className="qst-header">
        <div>
          <h1 id="qst-heading" className="qd-title-accent">Restaurant settings</h1>
          <p>Your profile, your hours, how diners pay, your BIR details and whether you are taking orders.</p>
        </div>
        {draft && (
          <div className="qst-header__actions">
            {dirty && <button className="qst-button" type="button" disabled={busy} onClick={() => settings && apply(settings)}>Discard changes</button>}
            <button className="qst-button qst-button--primary" type="button" disabled={busy || !dirty} {...demo} onClick={() => void save()}>{busy ? "Saving…" : "Save changes"}</button>
          </div>
        )}
      </header>

      {loadState === "loading" && <p className="qst-state" role="status">Loading settings…</p>}
      {loadState === "error" && (
        <div className="qst-state" role="alert">
          <h2>Settings could not load</h2>
          <p>Check your connection and try again.</p>
          <button className="qst-button qst-button--primary" type="button" onClick={() => { setLoadState("loading"); void load(); }}>Try again</button>
        </div>
      )}

      {notice && <p className={`qst-notice qst-notice--${notice.tone}`} role={notice.tone}>{notice.text}</p>}

      {loadState === "ready" && settings && draft && (
        <div className="qst-cards">
          <OrderingSwitchCard
            ordering={settings.ordering}
            note={note}
            busy={locked}
            onNoteChange={(value) => { setNote(value); setNotice(undefined); }}
            onPause={() => void switchOrdering("pause")}
            onResume={() => void switchOrdering("resume")}
          />
          <RestaurantProfileCard
            name={draft.name}
            slug={settings.slug}
            logoImageId={draft.logoImageId}
            busy={locked}
            onNameChange={(name) => updateDraft({ name })}
            onLogoChange={(logoImageId) => updateDraft({ logoImageId })}
          />
          <OrderingModeCard mode={draft.orderingMode} busy={locked} onChange={(orderingMode) => updateDraft({ orderingMode })} />
          <OpeningHoursEditor hours={draft.hours} openNow={settings.openNow} busy={locked} onChange={(hours) => updateDraft({ hours })} />
          <PaymentMethodsCard
            supported={settings.paymentMethods.supported}
            selected={selectedMethods(draft, settings)}
            busy={locked}
            onChange={(paymentMethods: PaymentMethod[]) => updateDraft({ paymentMethods })}
          />
          <ServiceChargeCard percent={draft.serviceChargePercent} busy={locked} onChange={(serviceChargePercent) => updateDraft({ serviceChargePercent })} />
          <StationsCard />
          <TaxSettingsCard
            tax={draft.tax}
            official={settings.tax?.official ?? false}
            seriesLocked={settings.tax?.invoiceSeriesLocked ?? false}
            seriesExhausted={settings.tax?.invoiceSeriesExhausted ?? false}
            busy={locked}
            onChange={(tax: TaxDraft) => updateDraft({ tax })}
          />
          <PrivacyCard
            privacy={draft.privacy}
            state={settings.privacy}
            busy={locked}
            publishing={publishing}
            onChange={(privacy: PrivacyDraft) => updateDraft({ privacy })}
            onPublish={() => void publishNotice()}
          />
        </div>
      )}
    </section>
  );
}
