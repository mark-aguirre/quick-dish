import type { Metadata } from "next";
import Link from "next/link";
import { ForgotPasswordForm } from "../../components/ForgotPasswordForm";

export const metadata: Metadata = {
  title: "Reset your password",
  robots: { index: false, follow: false },
};

/** Where a staff member asks for a reset link. The restaurant code carries over from the sign-in form. */
export default async function ForgotPasswordPage({ searchParams }: Readonly<{ searchParams: Promise<Record<string, string | string[] | undefined>> }>) {
  const { code } = await searchParams;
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
        <h1 className="qs-login__title">Reset your password</h1>
        <p>Enter your restaurant code and email and we&apos;ll send you a link.</p>
        <ForgotPasswordForm initialCode={typeof code === "string" ? code : ""} />
        <p className="qs-auth-switch">
          <Link className="qs-link" href="/login">Back to sign in</Link>
        </p>
      </div>
    </main>
  );
}
