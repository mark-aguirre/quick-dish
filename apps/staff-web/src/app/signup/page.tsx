import type { Metadata } from "next";
import Link from "next/link";
import { redirect } from "next/navigation";
import { SignupForm } from "../../components/SignupForm";
import { homePathFor } from "../../lib/staff-access";
import { getStaffSession } from "../../lib/staff-session";

export const metadata: Metadata = { title: "Create restaurant account" };

export default async function SignupPage() {
  const session = await getStaffSession();
  const home = session ? homePathFor(session.profile.roles) : null;
  if (home) redirect(home);

  return (
    <main className="qs-login qs-signup">
      <div className="qs-login__panel qs-signup__panel">
        <p className="qs-brand qs-brand--light">
          <span className="qs-brand__mark" aria-hidden="true">
            {/* eslint-disable-next-line @next/next/no-img-element */}
            <img src="/assets/quickdish/brand/quickdish-mascot.webp" width="64" height="64" alt="" />
          </span>
          <span className="qs-brand__name">QuickDish</span>
          <span className="qs-brand__product">Staff</span>
        </p>
        <div className="qs-login__heading">
          <h1 className="qs-login__title">Create your QuickDish restaurant</h1>
          <p className="qs-login__intro">Set up your restaurant and administrator account.</p>
        </div>
        <SignupForm />
        <p className="qs-auth-switch">Already have an account? <Link className="qs-link" href="/login">Sign in</Link></p>
      </div>
    </main>
  );
}
