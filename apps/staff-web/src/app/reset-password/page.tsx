import type { Metadata } from "next";
import { SetPasswordForm } from "../../components/SetPasswordForm";

export const metadata: Metadata = {
  title: "Choose a new password",
  robots: { index: false, follow: false },
};

const INVALID_LINK = "This reset link is invalid or has expired. Ask for a new one.";

/**
 * Where a staff member chooses a new password from a reset link. Saving it ends every other session of that
 * account, so the person signs in again with the password they just chose.
 */
export default function ResetPasswordPage() {
  return (
    <main className="qs-login">
      <div className="qs-login__panel">
        <p className="qs-brand qs-brand--light">
          <span className="qs-brand__mark" aria-hidden="true">
            {/* eslint-disable-next-line @next/next/no-img-element */}
            <img src="/assets/quickdish/brand/quickdish-mascot.webp" width="64" height="64" alt="" />
          </span>
          <span className="qs-brand__name">QuickDish</span>
          <span className="qs-brand__product">Staff</span>
        </p>
        <h1 className="qs-login__title">Choose a new password</h1>
        <p>Saving it signs you out everywhere else.</p>
        <SetPasswordForm
          endpoint="/api/auth/password-reset/confirm"
          nextFlag="reset"
          submitLabel="Save password"
          invalidLinkMessage={INVALID_LINK}
        />
      </div>
    </main>
  );
}
