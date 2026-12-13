"use client";

import { Button, Field } from "@quickdish/ui";
import { useRouter } from "next/navigation";
import { useEffect, useRef, useState } from "react";
import type { FormEvent } from "react";

const MIN_PASSWORD = 12;
const MAX_PASSWORD = 128;
const TOKEN = /^[A-Za-z0-9_-]{43}$/;
const UNAVAILABLE = "We couldn't save your password right now. Try again in a moment.";

interface SetPasswordFormProps {
  /** The BFF route this form posts to: the invitation accept route or the reset confirm route. */
  endpoint: string;
  /**
   * The flag the sign-in page reads to choose its confirmation: `welcome` after a first password,
   * `reset` after a changed one. A flag rather than a callback, because a server component renders this.
   */
  nextFlag: "welcome" | "reset";
  submitLabel: string;
  /** What to say when the link itself cannot be used. One message, because the API makes no distinction. */
  invalidLinkMessage: string;
}

/**
 * Asks for a new password twice and posts it with the link's token.
 *
 * The token is read from the address bar once and then removed with `history.replaceState`, so it does not sit
 * in the URL while the person types, does not travel on in a referrer, and does not end up in the browser's
 * history. It is held in this component's state only, and the page it posts to returns no token and sets no
 * cookies.
 */
export function SetPasswordForm({ endpoint, nextFlag, submitLabel, invalidLinkMessage }: Readonly<SetPasswordFormProps>) {
  const [credential, setCredential] = useState<{ code: string; token: string }>();
  const [password, setPassword] = useState("");
  const [confirmation, setConfirmation] = useState("");
  const [fieldError, setFieldError] = useState<string>();
  const [failure, setFailure] = useState<string>();
  const [submitting, setSubmitting] = useState(false);
  const alert = useRef<HTMLDivElement>(null);
  const router = useRouter();

  useEffect(() => {
    const query = new URLSearchParams(window.location.search);
    const code = (query.get("code") ?? "").trim();
    const token = query.get("token") ?? "";
    // Drop the token from the address bar before anything else happens on this page.
    window.history.replaceState(null, "", window.location.pathname + (code ? `?code=${encodeURIComponent(code)}` : ""));
    const usable = code !== "" && TOKEN.test(token);
    const timer = window.setTimeout(() => {
      if (usable) setCredential({ code, token });
      else setFailure(invalidLinkMessage);
    }, 0);
    return () => window.clearTimeout(timer);
  }, [invalidLinkMessage]);

  useEffect(() => {
    if (failure) alert.current?.focus();
  }, [failure]);

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (submitting || !credential) return;
    if (password.length < MIN_PASSWORD || password.length > MAX_PASSWORD) {
      setFieldError(`Use a password of at least ${MIN_PASSWORD} characters.`);
      return;
    }
    if (password !== confirmation) {
      setFieldError("Both passwords must match.");
      return;
    }
    setFieldError(undefined);
    setFailure(undefined);
    setSubmitting(true);
    try {
      const response = await fetch(endpoint, {
        method: "POST",
        credentials: "same-origin",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ restaurantSlug: credential.code, token: credential.token, password }),
      });
      if (response.status === 401) {
        setCredential(undefined);
        setFailure(invalidLinkMessage);
        setSubmitting(false);
        return;
      }
      if (response.status === 400) {
        setFieldError(`Use a password of at least ${MIN_PASSWORD} characters.`);
        setSubmitting(false);
        return;
      }
      if (!response.ok) {
        setFailure(response.status === 429 ? "Too many attempts. Wait a few minutes, then try again." : UNAVAILABLE);
        setSubmitting(false);
        return;
      }
      router.replace(`/login?code=${encodeURIComponent(credential.code)}&${nextFlag}=1`);
      router.refresh();
    } catch {
      setFailure(UNAVAILABLE);
      setSubmitting(false);
    }
  }

  return (
    <form className="qs-form" method="post" noValidate onSubmit={submit}>
      {failure ? (
        <div className="qs-alert" role="alert" tabIndex={-1} ref={alert}>
          {failure}
        </div>
      ) : null}
      <Field
        label="New password"
        name="password"
        type="password"
        autoComplete="new-password"
        hint={`Use at least ${MIN_PASSWORD} characters.`}
        required
        disabled={!credential}
        value={password}
        error={fieldError}
        onChange={(event) => { setPassword(event.target.value); setFieldError(undefined); }}
      />
      <Field
        label="Confirm password"
        name="confirmation"
        type="password"
        autoComplete="new-password"
        required
        disabled={!credential}
        value={confirmation}
        onChange={(event) => { setConfirmation(event.target.value); setFieldError(undefined); }}
      />
      <Button type="submit" loading={submitting} disabled={!credential}>
        {submitting ? "Saving" : submitLabel}
      </Button>
    </form>
  );
}
