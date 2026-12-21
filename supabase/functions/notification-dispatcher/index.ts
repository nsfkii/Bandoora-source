import { classifyFcmResult, decodeServiceAccount, fcmData, isSafeUuid, workerAuthorized } from "./logic.ts";

const jsonHeaders = { "content-type": "application/json; charset=utf-8", "cache-control": "no-store" };
const respond = (status: number, body: Record<string, unknown>) => new Response(JSON.stringify(body), { status, headers: jsonHeaders });

function base64Url(bytes: Uint8Array): string {
  let binary = "";
  for (const byte of bytes) binary += String.fromCharCode(byte);
  return btoa(binary).replaceAll("+", "-").replaceAll("/", "_").replaceAll("=", "");
}

function pemBytes(pem: string): ArrayBuffer {
  const data = pem.replace(/-----BEGIN PRIVATE KEY-----|-----END PRIVATE KEY-----|\s/g, "");
  const binary = atob(data);
  const bytes = Uint8Array.from(binary, (c) => c.charCodeAt(0));
  return bytes.buffer.slice(bytes.byteOffset, bytes.byteOffset + bytes.byteLength) as ArrayBuffer;
}

let cachedGoogleToken: { value: string; expiresAt: number } | null = null;
async function googleAccessToken(account: { clientEmail: string; privateKey: string }): Promise<string> {
  if (cachedGoogleToken && cachedGoogleToken.expiresAt > Date.now() + 60_000) return cachedGoogleToken.value;
  const now = Math.floor(Date.now() / 1000);
  const header = base64Url(new TextEncoder().encode(JSON.stringify({ alg: "RS256", typ: "JWT" })));
  const payload = base64Url(new TextEncoder().encode(JSON.stringify({
    iss: account.clientEmail,
    scope: "https://www.googleapis.com/auth/firebase.messaging",
    aud: "https://oauth2.googleapis.com/token",
    iat: now,
    exp: now + 3600,
  })));
  const input = `${header}.${payload}`;
  const key = await crypto.subtle.importKey("pkcs8", pemBytes(account.privateKey), { name: "RSASSA-PKCS1-v1_5", hash: "SHA-256" }, false, ["sign"]);
  const signature = new Uint8Array(await crypto.subtle.sign("RSASSA-PKCS1-v1_5", key, new TextEncoder().encode(input)));
  const assertion = `${input}.${base64Url(signature)}`;
  const response = await fetch("https://oauth2.googleapis.com/token", {
    method: "POST", headers: { "content-type": "application/x-www-form-urlencoded" },
    body: new URLSearchParams({ grant_type: "urn:ietf:params:oauth:grant-type:jwt-bearer", assertion }),
    signal: AbortSignal.timeout(15_000),
  });
  if (!response.ok) throw new Error("GoogleOAuthRejected");
  const body = await response.json().catch(() => null);
  if (typeof body?.access_token !== "string" || !Number.isFinite(body?.expires_in)) throw new Error("GoogleOAuthShape");
  cachedGoogleToken = { value: body.access_token, expiresAt: Date.now() + Math.min(3500, body.expires_in) * 1000 };
  return cachedGoogleToken.value;
}

async function rpc<T>(base: string, serviceKey: string, name: string, args: Record<string, unknown>): Promise<T> {
  const response = await fetch(`${base}/rest/v1/rpc/${name}`, {
    method: "POST",
    headers: { apikey: serviceKey, authorization: `Bearer ${serviceKey}`, "content-type": "application/json" },
    body: JSON.stringify(args),
    signal: AbortSignal.timeout(15_000),
  });
  if (!response.ok) throw new Error("RpcRejected");
  return await response.json() as T;
}

async function sendFcm(projectId: string, token: string, data: Record<string, string>, accessToken: string): Promise<{ ok: boolean; errorCode?: string; messageName?: string }> {
  const response = await fetch(`https://fcm.googleapis.com/v1/projects/${projectId}/messages:send`, {
    method: "POST",
    headers: { authorization: `Bearer ${accessToken}`, "content-type": "application/json" },
    body: JSON.stringify({ message: { token, data, android: { priority: "normal" } } }),
    signal: AbortSignal.timeout(15_000),
  });
  const body = await response.json().catch(() => null);
  const errorCode = classifyFcmResult(response.status, body);
  if (errorCode) return { ok: false, errorCode };
  return { ok: true, messageName: typeof body?.name === "string" ? body.name : undefined };
}

function serviceRoleKey(): string | null {
  const legacy = Deno.env.get("SUPABASE_SERVICE_ROLE_KEY");
  if (legacy) return legacy;
  try {
    const configured = JSON.parse(Deno.env.get("SUPABASE_SECRET_KEYS") ?? "null");
    const value = configured?.default;
    return typeof value === "string" && value.length >= 32 ? value : null;
  } catch {
    return null;
  }
}

Deno.serve(async (request) => {
  if (request.method !== "POST") return respond(405, { error: "method_not_allowed" });
  const dispatchSecret = Deno.env.get("NOTIFICATION_DISPATCH_SECRET");
  if (!workerAuthorized(request.headers.get("x-notification-dispatch-secret"), dispatchSecret ?? null)) return respond(401, { error: "unauthorized" });
  const base = Deno.env.get("SUPABASE_URL");
  const serviceKey = serviceRoleKey();
  const account = decodeServiceAccount(Deno.env.get("FIREBASE_SERVICE_ACCOUNT_JSON") ?? "");
  if (!base || !serviceKey || !account || account.projectId !== "bandoora-app") return respond(503, { error: "worker_not_configured" });
  try {
    const jobs = await rpc<Array<Record<string, unknown>>>(base, serviceKey, "claim_notification_dispatch_jobs", { p_batch_size: 1 });
    if (!Array.isArray(jobs) || jobs.length > 1) return respond(503, { error: "worker_response_invalid" });
    let completed = 0;
    let deferred = 0;
    let token: string | null = null;
    for (const job of jobs) {
      const eventId = job.event_id;
      const claim = job.claim_token;
      if (!isSafeUuid(eventId) || !isSafeUuid(claim) || !isSafeUuid(job.destination_id)) { deferred++; continue; }
      try {
        const prepared = await rpc<boolean>(base, serviceKey, "prepare_notification_delivery_targets", { p_event_id: eventId, p_claim_token: claim });
        if (prepared === false) { completed++; continue; }
        if (prepared !== true) throw new Error("RecipientSnapshotInvalid");
        const accessToken: string = token !== null ? token : await googleAccessToken(account);
        token = accessToken;
        const targets = await rpc<Array<Record<string, unknown>>>(base, serviceKey, "claim_notification_delivery_targets", {
          p_event_id: eventId, p_event_claim_token: claim, p_batch_size: 20,
        });
        if (!Array.isArray(targets) || targets.length > 20) throw new Error("DeliveryClaimInvalid");
        for (let offset = 0; offset < targets.length; offset += 5) {
          const batch = targets.slice(offset, offset + 5);
          await Promise.all(batch.map(async (target) => {
          const installationId = target.installation_id;
          const deliveryClaim = target.delivery_claim_token;
          const fcmToken = target.fcm_token;
          if (!isSafeUuid(installationId) || !isSafeUuid(deliveryClaim) || typeof fcmToken !== "string" || fcmToken.length < 32 || fcmToken.length > 4096) {
            deferred++;
            return;
          }
          const data = fcmData({
            event_id: eventId, destination_id: job.destination_id, title: job.title, message: job.message,
            recipient_role: target.recipient_role,
            recipient_id: target.recipient_user_id ?? "",
          });
          if (!data) throw new Error("EventPayloadInvalid");
          const sent = await sendFcm(account.projectId, fcmToken, data, accessToken);
          await rpc<boolean>(base, serviceKey, "finish_notification_delivery", {
            p_event_id: eventId, p_installation_id: installationId, p_delivery_claim_token: deliveryClaim,
            p_success: sent.ok, p_error_code: sent.errorCode ?? null, p_fcm_message_name: sent.messageName ?? null,
          });
          }));
        }
        const state = await rpc<string>(base, serviceKey, "finish_notification_dispatch_job", { p_event_id: eventId, p_claim_token: claim });
        if (state === "COMPLETE" || state === "FAILED_REVIEW") completed++; else deferred++;
      } catch {
        // Never log tokens, project secrets, error bodies, or private object data.
        console.warn(JSON.stringify({ event_id: eventId, stage: "dispatch_event", code: "EVENT_DEFERRED" }));
        deferred++;
      }
    }
    return respond(200, { claimed: jobs.length, completed, deferred });
  } catch {
    console.warn(JSON.stringify({ stage: "claim_jobs", code: "CLAIM_RPC_FAILED" }));
    return respond(503, { error: "worker_unavailable" });
  }
});
