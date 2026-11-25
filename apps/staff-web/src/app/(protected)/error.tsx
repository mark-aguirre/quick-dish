"use client";

import { Button } from "@quickdish/ui";

export default function ProtectedError({ reset }: Readonly<{ error: Error & { digest?: string }; reset: () => void }>) {
  return (
    <section className="qs-page" aria-labelledby="page-title">
      <h1 id="page-title" className="qs-page__title">
        Something went wrong
      </h1>
      <p className="qs-page__note">This page couldn&apos;t load. Try again, and if it keeps happening, tell your administrator.</p>
      <div>
        <Button onClick={reset}>Try again</Button>
      </div>
    </section>
  );
}