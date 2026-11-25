import Link from "next/link";

export default function Forbidden() {
  return (
    <section className="qs-page" aria-labelledby="page-title">
      <h1 id="page-title" className="qs-page__title">
        You don&apos;t have access to this page
      </h1>
      <p className="qs-page__note">Your account doesn&apos;t include this area. Ask a restaurant administrator if you need it.</p>
      <Link className="qs-link qd-focusable" href="/">
        Back to your start page
      </Link>
    </section>
  );
}