import type { Metadata } from "next";
import Image from "next/image";
import Link from "next/link";
import { redirect } from "next/navigation";
import { DemoChooser } from "../../components/DemoChooser";
import { LoginForm } from "../../components/LoginForm";
import { homePathFor } from "../../lib/staff-access";
import { demoExperiencesAvailable } from "../../lib/staff-demo";
import { staffLoginDefaults } from "../../lib/staff-env";
import { getStaffSession } from "../../lib/staff-session";

export const metadata: Metadata = { title: "Sign in" };

export default async function LoginPage({ searchParams }: Readonly<{ searchParams: Promise<Record<string, string | string[] | undefined>> }>) {
  const session = await getStaffSession();
  const home = session ? homePathFor(session.profile.roles) : null;
  if (home) redirect(home);

  const { session: reason, code, welcome, reset } = await searchParams;
  const defaults = staffLoginDefaults();
  const demoExperiences = demoExperiencesAvailable();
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
    <main className="qs-signin">
      {/* Below 1024px the brand panel collapses to this slim header; above it, the panel takes over. */}
      <header className="qs-signin__header">
        <p className="qs-signin__brand">
          <Image src="/auth/quickdish-icon.png" width={32} height={32} alt="" priority />
          QuickDish
        </p>
      </header>
      <section className="qs-signin__panel" aria-labelledby="qs-signin-headline">
        <span className="qs-signin__pattern" aria-hidden="true" />
        <p className="qs-signin__brand">
          <Image src="/auth/quickdish-icon.png" width={40} height={40} alt="" priority />
          QuickDish
        </p>
        <div className="qs-signin__hero">
          <Image src="/auth/hero-counter.png" width={420} height={420} alt="The QuickDish mascot plating an order at the pass counter" priority />
          {/* Styled as a headline but not a heading: the page's first heading has to be the h1 below. */}
          <p className="qs-signin__headline" id="qs-signin-headline">Ready for service?</p>
          <p className="qs-signin__tagline">Orders, tables, and kitchen updates in one place.</p>
        </div>
      </section>
      <div className="qs-signin__pane">
        <div className="qs-signin__column">
          <p className="qs-signin__pill">STAFF PORTAL</p>
          <h1 className="qs-signin__title">Sign in to QuickDish</h1>
          <p className="qs-signin__subtitle">Enter your details to open your restaurant workspace.</p>
          <LoginForm sessionEnded={reason === "ended"} confirmation={confirmation} initialValues={initialValues} />
          {/* Server-side check: a deployment with the demo off ships no markup and no hint that it exists, and
              one that configured only the console visitor ships that single choice. */}
          {demoExperiences.length > 0 ? <DemoChooser experiences={demoExperiences} /> : null}
          <p className="qs-signin__footer">
            New to QuickDish? <Link className="qs-link" href="/signup">Create a restaurant account</Link>
          </p>
        </div>
      </div>
    </main>
  );
}