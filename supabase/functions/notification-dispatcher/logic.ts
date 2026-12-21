export type SafeRpcError = "RPC_TRANSPORT" | "RPC_REJECTED" | "RPC_SHAPE";

export function classifyFcmResult(status: number, body: unknown): string | null {
  if (status >= 200 && status < 300) return null;
  const error = typeof body === "object" && body !== null ? (body as Record<string, unknown>).error : null;
  const details = typeof error === "object" && error !== null ? (error as Record<string, unknown>).details : null;
  const detailText = Array.isArray(details) ? JSON.stringify(details) : "";
  if (detailText.includes("UNREGISTERED")) return "UNREGISTERED";
  if (status === 429) return "FcmRateLimited";
  if (status >= 500) return "FcmServerError";
  if (status === 401 || status === 403) return "FcmAuthorizationError";
  if (status === 400) return "FcmInvalidRequest";
  return "FcmHttpError";
}

export function isSafeUuid(value: unknown): value is string {
  return typeof value === "string" && /^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i.test(value);
}

export function workerAuthorized(candidate: string | null, expected: string | null): boolean {
  return Boolean(candidate && expected && candidate.length >= 32 && candidate === expected);
}

export function fcmData(event: Record<string, unknown>): Record<string, string> | null {
  if (!isSafeUuid(event.event_id) || !isSafeUuid(event.destination_id)) return null;
  if (typeof event.title !== "string" || typeof event.message !== "string") return null;
  if (event.title.length > 80 || event.message.length > 180) return null;
  if (event.recipient_role !== "GUEST" && event.recipient_role !== "USER") return null;
  if (event.recipient_role === "USER" && !isSafeUuid(event.recipient_id)) return null;
  if (event.recipient_role === "GUEST" && event.recipient_id !== "") return null;
  return {
    event_id: event.event_id,
    destination_id: event.destination_id,
    title: event.title,
    message: event.message,
    recipient_role: event.recipient_role,
    recipient_id: typeof event.recipient_id === "string" ? event.recipient_id : "",
  };
}

export function decodeServiceAccount(raw: string): { clientEmail: string; privateKey: string; projectId: string } | null {
  try {
    const parsed = JSON.parse(raw);
    if (typeof parsed.client_email !== "string" || typeof parsed.private_key !== "string" ||
      typeof parsed.project_id !== "string" || !parsed.client_email.endsWith(".iam.gserviceaccount.com") ||
      !parsed.private_key.includes("BEGIN PRIVATE KEY") || !/^[a-z0-9-]{4,64}$/.test(parsed.project_id)) return null;
    return { clientEmail: parsed.client_email, privateKey: parsed.private_key, projectId: parsed.project_id };
  } catch {
    return null;
  }
}
