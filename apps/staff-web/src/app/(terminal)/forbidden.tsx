import Link from "next/link";

/** The 403 for the launcher, drawn without the console shell the launcher also leaves out. */
export default function Forbidden() {
  return (
    <main className="qh-forbidden" id="main">
      <h1 className="qs-page__title">You don&apos;t have access to this page</h1>
      <p className="qs-page__note">Your account doesn&apos;t include this area. Ask a restaurant administrator if you need it.</p>
      <Link className="qs-link qd-focusable" href="/">
        Back to your start page
      </Link>
    </main>
  );
}
