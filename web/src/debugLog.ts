// Ephemeral debug logging for booking/payment responses. Nothing here is
// persisted: output goes to console.debug and to an in-memory slot on
// `window` that disappears on reload. Responses carry payment-gateway auth
// tokens and the customer's phone/email, so everything is redacted first.

const SENSITIVE_KEY = /token|phone|email|customerid|firstname|lastname|secret|signature|auth|password|otp|qr|ticketnumber/i;

function redactUrl(value: string): string {
  try {
    const u = new URL(value);
    return `${u.origin}${u.pathname}${u.search || u.hash ? "?[redacted]" : ""}`;
  } catch {
    return value;
  }
}

export function redact(value: unknown, key = ""): unknown {
  if (value === null || value === undefined) return value;
  if (SENSITIVE_KEY.test(key)) return "[redacted]";
  if (Array.isArray(value)) return value.map((v) => redact(v, key));
  if (typeof value === "object") {
    return Object.fromEntries(Object.entries(value).map(([k, v]) => [k, redact(v, k)]));
  }
  // Payment/return links can embed per-order tokens in the query string.
  if (typeof value === "string" && /^https?:\/\//.test(value)) return redactUrl(value);
  return value;
}

declare global {
  interface Window {
    __lastBooking?: { label: string; at: string; body: unknown };
  }
}

/** Log a redacted copy and keep only the latest one in memory. */
export function logBooking(label: string, body: unknown) {
  const safe = redact(body);
  window.__lastBooking = { label, at: new Date().toISOString(), body: safe };
  console.debug(`[booking] ${label}`, safe);
}
