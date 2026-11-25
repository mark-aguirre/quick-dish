import { Button, Money } from "@quickdish/ui";

// Server Component on purpose (no "use client"). Built only when QD_UI_BOUNDARY_FIXTURE=1; see next.config.ts.
export default function UiBoundaryFixture() {
  return (
    <main>
      <Money centavos={43500} />
      <Button>Boundary check</Button>
    </main>
  );
}