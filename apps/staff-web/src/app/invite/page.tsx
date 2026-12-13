import type { Metadata } from "next";
import { SetPasswordForm } from "../../components/SetPasswordForm";

export const metadata: Metadata = {
  title: "Set your password",
  robots: { index: false, follow: false },
};

const INVALID_LINK = "This invitation link is invalid or has expired. Ask an administrator to send a new one.";

/**
 * Where an invited person sets their first password. It is reachable without a session, which is why it reads the
 * link's token in the browser and removes it from the address bar at once, and why finishing sends the person to
 * the sign-in page rather than starting a session here.
 */
export default function InvitePage() {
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
        <h1 className="qs-login__title">Set your password</h1>
        <p>You&apos;re joining your restaurant&apos;s team on QuickDish. Choose a password to finish.</p>
        <SetPasswordForm
          endpoint="/api/auth/invitation/accept"
          nextFlag="welcome"
          submitLabel="Set password"
          invalidLinkMessage={INVALID_LINK}
        />
      </div>
    </main>
  );
}
