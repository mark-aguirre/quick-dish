"use client";

import { Button, Field } from "@quickdish/ui";
import { Eye, EyeOff } from "lucide-react";
import Link from "next/link";
import { useRouter } from "next/navigation";
import { useEffect, useRef, useState } from "react";
import type { FormEvent } from "react";

type FieldName = "restaurantSlug" | "email" | "password";

const REQUIRED_MESSAGES: Record<FieldName, string> = {
  restaurantSlug: "Enter your restaurant code.",
  email: "Enter your email address.",
  password: "Enter your password.",
};

const SIGN_IN_FAILED = "We couldn't sign you in. Check the restaurant code, email and password, then try again.";
const UNAVAILABLE = "Sign-in is unavailable right now. Try again in a moment.";
const EMPTY_VALUES: Record<FieldName, string> = { restaurantSlug: "", email: "", password: "" };

function messageFor(status: number): string {
  switch (status) {
    case 400:
    case 401:
      return SIGN_IN_FAILED;
    case 403:
      return "Sign-in couldn't be completed from this page. Reload it and try again.";
    case 429:
      return "Too many sign-in attempts. Wait a few minutes, then try again.";
    default:
      return UNAVAILABLE;
  }
}

/**
 * The staff sign-in form. It posts the credentials to this origin's `/api/auth/login` only; the answer is an
 * empty `204` whose cookies the browser keeps out of reach of scripts. Credentials are never stored in browser
 * storage; a server-rendered local E2E environment may supply test-only initial values.
 */
export function LoginForm({ sessionEnded = false, confirmation, initialValues }: Readonly<{
  sessionEnded?: boolean;
  /** A message from the page a mailed link finished on: a password was set, or changed. */
  confirmation?: string;
  initialValues?: Record<FieldName, string>;
}>) {
  const router = useRouter();
  const [values, setValues] = useState<Record<FieldName, string>>(() => initialValues ?? EMPTY_VALUES);
  const [fieldErrors, setFieldErrors] = useState<Partial<Record<FieldName, string>>>({});
  const [failure, setFailure] = useState<string | null>(null);
  const [submitting, setSubmitting] = useState(false);
  const [passwordShown, setPasswordShown] = useState(false);
  const inputs = useRef<Partial<Record<FieldName, HTMLInputElement | null>>>({});
  const alert = useRef<HTMLDivElement>(null);

  useEffect(() => {
    if (failure) alert.current?.focus();
  }, [failure]);

  function update(name: FieldName, value: string) {
    setValues((current) => ({ ...current, [name]: value }));
    setFieldErrors((current) => (current[name] ? { ...current, [name]: undefined } : current));
  }

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (submitting) return;
    const missing = (Object.keys(REQUIRED_MESSAGES) as FieldName[]).filter((name) => values[name].trim() === "");
    if (missing.length > 0) {
      setFieldErrors(Object.fromEntries(missing.map((name) => [name, REQUIRED_MESSAGES[name]])));
      inputs.current[missing[0]]?.focus();
      return;
    }
    setFailure(null);
    setSubmitting(true);
    try {
      const response = await fetch("/api/auth/login", {
        method: "POST",
        credentials: "same-origin",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify(values),
      });
      if (!response.ok) {
        setFailure(messageFor(response.status));
        setSubmitting(false);
        return;
      }
      router.replace("/");
      router.refresh();
    } catch {
      setFailure(UNAVAILABLE);
      setSubmitting(false);
    }
  }

  const typedCode = values.restaurantSlug.trim();
  const forgotHref = typedCode === "" ? "/forgot-password" : `/forgot-password?code=${encodeURIComponent(typedCode)}`;

  return (
    <form className="qs-form" method="post" noValidate onSubmit={submit}>
      {sessionEnded ? (
        <p className="qs-notice" role="status">
          Your session ended. Sign in again to continue.
        </p>
      ) : null}
      {confirmation ? (
        <p className="qs-notice" role="status">
          {confirmation}
        </p>
      ) : null}
      {failure ? (
        <div className="qs-alert" role="alert" tabIndex={-1} ref={alert}>
          {failure}
        </div>
      ) : null}
      <Field
        ref={(node) => {
          inputs.current.restaurantSlug = node;
        }}
        label="Restaurant code"
        name="restaurantSlug"
        placeholder="e.g. casa-verde"
        hint="The short code your restaurant uses, such as casa-verde."
        autoComplete="off"
        autoCapitalize="none"
        autoCorrect="off"
        spellCheck={false}
        required
        value={values.restaurantSlug}
        error={fieldErrors.restaurantSlug}
        onChange={(event) => update("restaurantSlug", event.target.value)}
      />
      <Field
        ref={(node) => {
          inputs.current.email = node;
        }}
        label="Email"
        name="email"
        type="email"
        placeholder="you@restaurant.com"
        autoComplete="username"
        autoCapitalize="none"
        spellCheck={false}
        required
        value={values.email}
        error={fieldErrors.email}
        onChange={(event) => update("email", event.target.value)}
      />
      <div className="qs-signin__password">
        <Field
          ref={(node) => {
            inputs.current.password = node;
          }}
          label="Password"
          name="password"
          type={passwordShown ? "text" : "password"}
          placeholder="Enter your password"
          autoComplete="current-password"
          required
          value={values.password}
          error={fieldErrors.password}
          onChange={(event) => update("password", event.target.value)}
        />
        <button
          type="button"
          className="qs-signin__reveal qd-focusable"
          aria-label={passwordShown ? "Hide password" : "Show password"}
          aria-pressed={passwordShown}
          onClick={() => setPasswordShown((shown) => !shown)}
        >
          {passwordShown
            ? <EyeOff size={20} aria-hidden="true" focusable="false" />
            : <Eye size={20} aria-hidden="true" focusable="false" />}
        </button>
      </div>
      <p className="qs-signin__forgot">
        {/* The code the person has already typed carries over, so they do not type it twice. */}
        <Link className="qs-link" href={forgotHref}>Forgot password?</Link>
      </p>
      <Button type="submit" loading={submitting}>
        {submitting ? "Signing in..." : "Sign in"}
      </Button>
    </form>
  );
}