export function formatPhp(centavos: number): string {
  return new Intl.NumberFormat("en-PH", { style: "currency", currency: "PHP", minimumFractionDigits: 2 }).format(centavos / 100);
}

export function formatManilaDateTime(value: string): string {
  return new Intl.DateTimeFormat("en-PH", { timeZone: "Asia/Manila", year: "numeric", month: "short", day: "numeric", hour: "numeric", minute: "2-digit" }).format(new Date(value));
}

export function formatManilaDate(value: string): string {
  return new Intl.DateTimeFormat("en-PH", { timeZone: "Asia/Manila", year: "numeric", month: "short", day: "numeric" }).format(new Date(value));
}

export function pesosToCentavos(value: string): number | undefined {
  if (!/^(0|[1-9]\d{0,10})(\.\d{1,2})?$/.test(value)) return undefined;
  const [pesos, fraction = ""] = value.split(".");
  const amount = Number(pesos) * 100 + Number(fraction.padEnd(2, "0"));
  return Number.isSafeInteger(amount) ? amount : undefined;
}

export function centavosToPesos(value: number): string { return (value / 100).toFixed(2); }
