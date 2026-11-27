"use client";

import { Button, Field } from "@quickdish/ui";
import { useRouter } from "next/navigation";
import { useEffect, useRef, useState } from "react";
import type { FormEvent } from "react";

type FieldName = "restaurantName" | "restaurantSlug" | "displayName" | "email" | "password" | "confirmPassword";
type SignupValues = Record<FieldName, string>;

const FIELD_ORDER: FieldName[] = ["restaurantName", "restaurantSlug", "displayName", "email", "password", "confirmPassword"];
const REQUIRED_MESSAGES: Record<FieldName, string> = {
  restaurantName: "Enter your restaurant name.",
  restaurantSlug: "Enter a restaurant code.",
  displayName: "Enter your name.",
  email: "Enter your email address.",
  password: "Enter a password.",
  confirmPassword: "Confirm your password.",
};
const EMPTY_VALUES: SignupValues = {
  restaurantName: "",
  restaurantSlug: "",
  displayName: "",
  email: "",
  password: "",
  confirmPassword: "",
};
const SLUG = /^[A-Za-z0-9]+(?:-[A-Za-z0-9]+)*$/;
const UNAVAILABLE = "Signup is unavailable right now. Try again in a moment.";

function messageFor(status: number): string {
  switch (status) {
    case 400:
      return "Check your details and try again.";
    case 409:
      return "That restaurant code is already in use. Choose another code or sign in.";
    case 429:
      return "Too many signup attempts. Wait a while, then try again.";
    default:
      return UNAVAILABLE;
  }
}

function validate(values: SignupValues): Partial<Record<FieldName, string>> {
  const errors: Partial<Record<FieldName, string>> = {};
  for (const name of FIELD_ORDER) {
    if (values[name].trim() === "") errors[name] = REQUIRED_MESSAGES[name];
  }
  if (!errors.restaurantSlug && !SLUG.test(values.restaurantSlug.trim())) {
    errors.restaurantSlug = "Use letters, numbers and single hyphens only.";
  }
  if (!errors.password && values.password.length < 12) {
    errors.password = "Use at least 12 characters.";
  }
  if (!errors.confirmPassword && values.confirmPassword !== values.password) {
    errors.confirmPassword = "Passwords must match.";
  }
  return errors;
}

/** Creates the restaurant and first administrator without storing credentials in browser storage. */
export function SignupForm() {
  const router = useRouter();
  const [values, setValues] = useState<SignupValues>(EMPTY_VALUES);
  const [fieldErrors, setFieldErrors] = useState<Partial<Record<FieldName, string>>>({});
  const [failure, setFailure] = useState<string | null>(null);
  const [submitting, setSubmitting] = useState(false);
  const [idempotencyKey, setIdempotencyKey] = useState(() => crypto.randomUUID());
  const attempted = useRef(false);
  const inputs = useRef<Partial<Record<FieldName, HTMLInputElement | null>>>({});
  const alert = useRef<HTMLDivElement>(null);

  useEffect(() => {
    if (failure) alert.current?.focus();
  }, [failure]);

  function update(name: FieldName, value: string) {
    if (attempted.current) {
      attempted.current = false;
      setIdempotencyKey(crypto.randomUUID());
    }
    setValues((current) => ({ ...current, [name]: value }));
    setFieldErrors((current) => (current[name] ? { ...current, [name]: undefined } : current));
  }

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (submitting) return;
    const errors = validate(values);
    const firstInvalid = FIELD_ORDER.find((name) => errors[name]);
    if (firstInvalid) {
      setFieldErrors(errors);
      inputs.current[firstInvalid]?.focus();
      return;
    }

    attempted.current = true;
    setFailure(null);
    setSubmitting(true);
    const request = {
      idempotencyKey,
      restaurantName: values.restaurantName,
      restaurantSlug: values.restaurantSlug,
      displayName: values.displayName,
      email: values.email,
      password: values.password,
    };
    try {
      const response = await fetch("/api/auth/signup", {
        method: "POST",
        credentials: "same-origin",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify(request),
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

  return (
    <form className="qs-form qs-signup-form" method="post" noValidate onSubmit={submit}>
      {failure ? <div className="qs-alert" role="alert" tabIndex={-1} ref={alert}>{failure}</div> : null}
      <fieldset className="qs-form__section">
        <legend className="qs-form__legend">Restaurant details</legend>
        <Field
          ref={(node) => {
            inputs.current.restaurantName = node;
          }}
          label="Restaurant name"
          name="restaurantName"
          autoComplete="organization"
          required
          value={values.restaurantName}
          error={fieldErrors.restaurantName}
          onChange={(event) => update("restaurantName", event.target.value)}
        />
        <Field
          ref={(node) => {
            inputs.current.restaurantSlug = node;
          }}
          label="Restaurant code"
          name="restaurantSlug"
          hint="Use lowercase letters, numbers and single hyphens, such as casa-verde."
          autoComplete="off"
          autoCapitalize="none"
          autoCorrect="off"
          spellCheck={false}
          required
          value={values.restaurantSlug}
          error={fieldErrors.restaurantSlug}
          onChange={(event) => update("restaurantSlug", event.target.value)}
        />
      </fieldset>
      <fieldset className="qs-form__section">
        <legend className="qs-form__legend">Administrator account</legend>
        <Field
          ref={(node) => {
            inputs.current.displayName = node;
          }}
          label="Your name"
          name="displayName"
          autoComplete="name"
          required
          value={values.displayName}
          error={fieldErrors.displayName}
          onChange={(event) => update("displayName", event.target.value)}
        />
        <Field
          ref={(node) => {
            inputs.current.email = node;
          }}
          label="Work email"
          name="email"
          type="email"
          autoComplete="email"
          autoCapitalize="none"
          spellCheck={false}
          required
          value={values.email}
          error={fieldErrors.email}
          onChange={(event) => update("email", event.target.value)}
        />
        <Field
          ref={(node) => {
            inputs.current.password = node;
          }}
          label="Password"
          name="password"
          type="password"
          hint="Use at least 12 characters."
          autoComplete="new-password"
          required
          value={values.password}
          error={fieldErrors.password}
          onChange={(event) => update("password", event.target.value)}
        />
        <Field
          ref={(node) => {
            inputs.current.confirmPassword = node;
          }}
          label="Confirm password"
          name="confirmPassword"
          type="password"
          autoComplete="new-password"
          required
          value={values.confirmPassword}
          error={fieldErrors.confirmPassword}
          onChange={(event) => update("confirmPassword", event.target.value)}
        />
      </fieldset>
      <Button type="submit" loading={submitting}>{submitting ? "Creating restaurant" : "Create restaurant"}</Button>
    </form>
  );
}
