"use client";

import { Button, Field } from "@quickdish/ui";
import { useEffect, useRef, useState } from "react";
import type { FormEvent } from "react";

const CONFIRMATION = "If that account exists, we've sent a reset link. Check your email.";
const UNAVAILABLE = "Password reset is unavailable right now. Try again in a moment.";

/**
 * Asks for a restaurant code and email and requests a reset link.
 *
 * It shows the same confirmation whether or not the pair names an account, because the API answers the same way:
 * telling a stranger which addresses are on a restaurant's team is not something this page gets to do.
 */
export function ForgotPasswordForm({ initialCode = "" }: Readonly<{ initialCode?: string }>) {
  const [restaurantSlug, setRestaurantSlug] = useState(initialCode);
  const [email, setEmail] = useState("");
  const [sent, setSent] = useState(false);
  const [fieldErrors, setFieldErrors] = useState<{ restaurantSlug?: string; email?: string }>({});
  const [failure, setFailure] = useState<string>();
  const [submitting, setSubmitting] = useState(false);
  const alert = useRef<HTMLDivElement>(null);

  useEffect(() => {
    if (failure) alert.current?.focus();
  }, [failure]);

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (submitting) return;
    const errors: { restaurantSlug?: string; email?: string } = {};
    if (restaurantSlug.trim() === "") errors.restaurantSlug = "Enter your restaurant code.";
    if (email.trim() === "") errors.email = "Enter your email address.";
    if (errors.restaurantSlug || errors.email) {
      setFieldErrors(errors);
      return;
    }
    setFieldErrors({});
    setFailure(undefined);
    setSubmitting(true);
    try {
      const response = await fetch("/api/auth/password-reset", {
        method: "POST",
        credentials: "same-origin",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ restaurantSlug: restaurantSlug.trim(), email: email.trim() }),
      });
      if (response.status === 429) {
        setFailure("Too many reset requests. Wait a few minutes, then try again.");
      } else if (!response.ok) {
        setFailure(UNAVAILABLE);
      } else {
        setSent(true);
      }
    } catch {
      setFailure(UNAVAILABLE);
    } finally {
      setSubmitting(false);
    }
  }

  if (sent) {
    return <p className="qs-notice" role="status">{CONFIRMATION}</p>;
  }

  return (
    <form className="qs-form" method="post" noValidate onSubmit={submit}>
      {failure ? (
        <div className="qs-alert" role="alert" tabIndex={-1} ref={alert}>
          {failure}
        </div>
      ) : null}
      <Field
        label="Restaurant code"
        name="restaurantSlug"
        hint="The short code your restaurant uses, such as casa-verde."
        autoComplete="off"
        autoCapitalize="none"
        autoCorrect="off"
        spellCheck={false}
        required
        value={restaurantSlug}
        error={fieldErrors.restaurantSlug}
        onChange={(event) => { setRestaurantSlug(event.target.value); setFieldErrors({}); }}
      />
      <Field
        label="Email"
        name="email"
        type="email"
        autoComplete="username"
        autoCapitalize="none"
        spellCheck={false}
        required
        value={email}
        error={fieldErrors.email}
        onChange={(event) => { setEmail(event.target.value); setFieldErrors({}); }}
      />
      <Button type="submit" loading={submitting}>
        {submitting ? "Sending" : "Send reset link"}
      </Button>
    </form>
  );
}
