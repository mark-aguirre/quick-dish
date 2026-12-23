import type { Metadata } from "next";
import Link from "next/link";
import { redirect } from "next/navigation";
import { ExploreDemoButton } from "../../components/ExploreDemoButton";
import { LoginForm } from "../../components/LoginForm";
import { homePathFor } from "../../lib/staff-access";
import { demoLoginEnabled } from "../../lib/staff-demo";
import { staffLoginDefaults } from "../../lib/staff-env";
import { getStaffSession } from "../../lib/staff-session";

export const metadata: Metadata = { title: "Sign in" };

export default async function LoginPage({ searchParams }: Readonly<{ searchParams: Promise<Record<string, string | string[] | undefined>> }>) {
  const session = await getStaffSession();
  const home = session ? homePathFor(session.profile.roles) : null;
  if (home) redirect(home);

  const { session: reason, code, welcome, reset } = await searchParams;
  const defaults = staffLoginDefaults();
  const prefilledCode = typeof code === "string" ? code : undefined;
  const initialValues = prefilledCode
    ? { restaurantSlug: prefilledCode, email: defaults?.email ?? "", password: defaults?.password ?? "" }
    : defaults;
  const confirmation = welcome === "1"
    ? "Your password is set. Sign in to continue."
    : reset === "1"
      ? "Your password has changed. Sign in with your new password."
      : undefined;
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
        <h1 className="qs-login__title">Sign in to QuickDish Staff</h1>
        <LoginForm sessionEnded={reason === "ended"} confirmation={confirmation} initialValues={initialValues} />
        {/* Server-side check: a deployment with the demo off ships no markup and no hint that it exists. */}
        {demoLoginEnabled() ? <ExploreDemoButton /> : null}
        <p className="qs-auth-switch">
          New to QuickDish? <Link className="qs-link" href="/signup">Create a restaurant account</Link>
        </p>
      </div>
    </main>
  );
}