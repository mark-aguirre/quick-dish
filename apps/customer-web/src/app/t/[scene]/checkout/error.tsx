"use client";

import { Button } from "@quickdish/ui";

interface ErrorProps {
  error: Error & { digest?: string };
  reset(): void;
}

/** Shown when checkout cannot load. The server's message is never shown; the digest lets staff find the log. */
export default function CheckoutError({ error, reset }: ErrorProps) {
  return (
    <main className="cm-status">
      <h1>We couldn’t open your order</h1>
      <p>Your order is saved on this phone. Check your connection and try again. If it keeps happening, ask your server for help.</p>
      <Button onClick={reset}>Try again</Button>
      {error.digest ? <p className="cm-status__reference">Reference: {error.digest}</p> : null}
    </main>
  );
}