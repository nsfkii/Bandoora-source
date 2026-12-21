export type BatchRequest = { ok: true; batchSize: number } | { ok: false };

export function parseBatchRequest(value: unknown): BatchRequest {
  if (value === null || typeof value !== "object" || Array.isArray(value)) return { ok: false };
  const keys = Object.keys(value);
  if (keys.length !== 1 || keys[0] !== "batchSize") return { ok: false };
  const batchSize = (value as { batchSize?: unknown }).batchSize;
  if (!Number.isInteger(batchSize) || (batchSize as number) < 1 || (batchSize as number) > 10) {
    return { ok: false };
  }
  return { ok: true, batchSize: batchSize as number };
}

const UUID = "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}";
const OBJECT_PATH = new RegExp(`^${UUID}/[a-z0-9][a-z0-9_-]{0,60}-${UUID}\\.jpg$`);

export function isApprovedObjectPath(value: unknown): value is string {
  return typeof value === "string" && OBJECT_PATH.test(value);
}

const SAFE_OWNER_CODE = /^[A-Za-z0-9][A-Za-z0-9_-]{0,60}$/;
const SAFE_REFERENCE_SLUG = /^[a-z0-9][a-z0-9_-]{0,60}$/;

/** Validates only server-registered, immutable reference paths returned by the trusted queue. */
export function isApprovedReferenceObjectPath(
  value: unknown,
  ownerType: unknown,
  ownerCode: unknown,
): value is string {
  if ((ownerType !== "REGION" && ownerType !== "CATEGORY")
      || typeof ownerCode !== "string" || !SAFE_OWNER_CODE.test(ownerCode)
      || typeof value !== "string") return false;
  const prefix = ownerType === "REGION" ? "regions" : "categories";
  const match = new RegExp(`^${prefix}/${escapeRegExp(ownerCode)}/([a-z0-9][a-z0-9_-]{0,60})-(${UUID})\\.jpg$`).exec(value);
  return match !== null && SAFE_REFERENCE_SLUG.test(match[1])
    && /^[0-9a-f-]{36}$/.test(match[2]);
}

function escapeRegExp(value: string): string {
  return value.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
}

export function safeFailureCode(value: string): string {
  return /^[A-Za-z][A-Za-z0-9_]{0,63}$/.test(value) ? value : "StorageFailure";
}

export type ExactInfoResult =
  | { data: unknown; error: null }
  | { data: null; error: { name?: unknown; status?: unknown; statusCode?: unknown; code?: unknown; message?: unknown } };

export type ExactObjectState = "PRESENT" | "ABSENT" | "UNKNOWN";

const SAFE_STORAGE_NAMES = new Set(["StorageApiError", "StorageUnknownError", "StorageError", "TypeError", "Error"]);
const SAFE_STORAGE_MESSAGES = new Set([
  "not_found", "Object not found", "Not Found", "HTTP 400 error", "HTTP 404 error",
  "Unauthorized", "InvalidJWT", "Network request failed", "Failed to fetch",
]);

function safeDiagnosticError(error: unknown): Record<string, unknown> {
  const value = error !== null && typeof error === "object" ? error as Record<string, unknown> : {};
  let constructorName: unknown;
  try { constructorName = error !== null && error !== undefined ? (error as { constructor?: { name?: unknown } }).constructor?.name : null; } catch { }
  const type = typeof constructorName === "string" && SAFE_STORAGE_NAMES.has(constructorName) ? constructorName : "Other";
  const name = typeof value.name === "string" && SAFE_STORAGE_NAMES.has(value.name) ? value.name : "Other";
  const status = typeof value.status === "number" && Number.isInteger(value.status) && value.status >= 100 && value.status <= 599
    ? value.status : null;
  const statusCode = typeof value.statusCode === "string" && (/^\d{3}$/.test(value.statusCode) || /^[A-Za-z][A-Za-z0-9_]{0,63}$/.test(value.statusCode))
    ? value.statusCode
    : typeof value.statusCode === "number" && Number.isInteger(value.statusCode) && value.statusCode >= 100 && value.statusCode <= 599
    ? value.statusCode : null;
  const code = typeof value.code === "string" && /^[A-Za-z][A-Za-z0-9_]{0,63}$/.test(value.code) ? value.code : null;
  const message = typeof value.message === "string" && SAFE_STORAGE_MESSAGES.has(value.message) ? value.message : "<redacted>";
  return { type, name, status, statusCode, code, message };
}

/** Sanitized single-job observability for the hosted exact Storage metadata probe. */
export function exactProbeLogEvent(
  jobId: string,
  result?: ExactInfoResult,
  thrown?: unknown,
): Record<string, unknown> {
  const safeJobId = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i.test(jobId)
    ? jobId : "invalid-job-id";
  if (thrown !== undefined) {
    return { event: "cleanup_exact_probe", jobId: safeJobId, stage: "exact_probe", source: "exception", outcome: "UNKNOWN", error: safeDiagnosticError(thrown) };
  }
  if (!result || (result.error !== null && (typeof result.error !== "object" || result.error === undefined))) {
    return { event: "cleanup_exact_probe", jobId: safeJobId, stage: "exact_probe", source: "unexpected_result_shape", outcome: "UNKNOWN", error: null };
  }
  const outcome = exactObjectState(result);
  if (result.error !== null) {
    return { event: "cleanup_exact_probe", jobId: safeJobId, stage: "exact_probe", source: "sdk_error", outcome, error: safeDiagnosticError(result.error) };
  }
  const data = result.data;
  const validSuccess = data !== null && typeof data === "object" && !Array.isArray(data)
    && typeof (data as { id?: unknown }).id === "string" && typeof (data as { name?: unknown }).name === "string";
  return {
    event: "cleanup_exact_probe", jobId: safeJobId, stage: "exact_probe",
    source: validSuccess ? "sdk_success" : "unexpected_success_shape", outcome, error: null,
  };
}

/**
 * `.info(path)` queries the exact object-info endpoint. Only the structured
 * Storage NoSuchKey response is proof of absence; generic 400/404 and all
 * transport/malformed errors stay ambiguous and retryable.
 */
export function exactObjectState(result: ExactInfoResult): ExactObjectState {
  if (result.error === null) {
    const data = result.data;
    if (data !== null && typeof data === "object" && !Array.isArray(data)
      && typeof (data as { id?: unknown }).id === "string"
      && typeof (data as { name?: unknown }).name === "string") return "PRESENT";
    return "UNKNOWN";
  }
  const error = result.error;
  // Preserve strict StorageApiError identity and NoSuchKey code. The crossed
  // HTTP/body status pair is accepted only with a known exact-absence message;
  // hosted worker v4 reported "Object not found", while the SDK mock reported
  // "not_found" for the same exact-object response.
  const statusCodeIs = (expected: number) => error.statusCode === expected || error.statusCode === String(expected);
  if (error.name === "StorageApiError" && error.code === "NoSuchKey"
    && ((error.status === 400 && statusCodeIs(400))
      || (error.status === 404 && statusCodeIs(404))
      || (error.status === 400 && statusCodeIs(404)
        && (error.message === "not_found" || error.message === "Object not found")))) return "ABSENT";
  return "UNKNOWN";
}

/** Completion is allowed only after exact absence and a resolved/ambiguous remove attempt. */
export function canCompleteCleanupAfterExactProbe(
  exactState: ExactObjectState,
  removeReturnedError: boolean,
  removeResponseValid: boolean,
): boolean {
  return exactState === "ABSENT" && (removeReturnedError || removeResponseValid);
}

export function removeResponseMatchesExactPath(value: unknown, bucket: string, path: string): boolean {
  if (!Array.isArray(value)) return false;
  // The SDK documents remove() as a successful FileObject[] response. An empty
  // array is still resolved by the exact `.info(path)` readback in the worker.
  return value.length === 0 || (value.length === 1 && value[0] !== null && typeof value[0] === "object"
    && (value[0] as { bucket_id?: unknown }).bucket_id === bucket
    && (value[0] as { name?: unknown }).name === path);
}
