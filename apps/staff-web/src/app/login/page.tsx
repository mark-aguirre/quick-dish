import type { Metadata } from "next";
import Link from "next/link";
import { redirect } from "next/navigation";
import { LoginForm } from "../../components/LoginForm";
import { homePathFor } from "../../lib/staff-access";
import { staffLoginDefaults } from "../../lib/staff-env";
import { getStaffSession } from "../../lib/staff-session";

export const metadata: Metadata = { title: "Sign in" };

export default async function LoginPage({ searchParams }: Readonly<{ searchParams: Promise<Record<string, string | string[] | undefined>> }>) {
  const session = await getStaffSession();
  const home = session ? homePathFor(session.profile.roles) : null;
  if (home) redirect(home);

  const { session: reason } = await searchParams;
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
        <LoginForm sessionEnded={reason === "ended"} initialValues={staffLoginDefaults()} />
        <p className="qs-auth-switch">
          New to QuickDish? <Link className="qs-link" href="/signup">Create a restaurant account</Link>
        </p>
      </div>
    </main>
  );
}