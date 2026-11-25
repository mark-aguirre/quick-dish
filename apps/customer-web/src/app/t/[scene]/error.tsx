"use client";

import { Button } from "@quickdish/ui";

interface ErrorProps {
  error: Error & { digest?: string };
  reset(): void;
}

/** Shown when the menu cannot be loaded. The server's message is never shown; the digest lets staff find the log. */
export default function MenuError({ error, reset }: ErrorProps) {
  return (
    <main className="cm-status">
      <h1>We couldn’t load the menu</h1>
      <p>Check your connection and try again. If it keeps happening, ask your server for help.</p>
      <Button onClick={reset}>Try again</Button>
      {error.digest ? <p className="cm-status__reference">Reference: {error.digest}</p> : null}
    </main>
  );
}
