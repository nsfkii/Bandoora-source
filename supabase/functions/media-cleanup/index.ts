import { withSupabase } from "npm:@supabase/server@1";
import { parseBatchRequest, isApprovedObjectPath, isApprovedReferenceObjectPath, safeFailureCode, exactObjectState, exactProbeLogEvent, removeResponseMatchesExactPath, canCompleteCleanupAfterExactProbe } from "./logic.ts";

const DESTINATION_BUCKET = "bandoora-destination-images";
const REFERENCE_BUCKET = "bandoora-reference-media";
const JSON_HEADERS = { "content-type": "application/json; charset=utf-8", "cache-control": "no-store" };

function response(status: number, body: Record<string, unknown>): Response {
  return new Response(JSON.stringify(body), { status, headers: JSON_HEADERS });
}

Deno.serve(withSupabase({ auth: "user" }, async (request, context) => {
  try {
    if (request.method !== "POST") return response(405, { error: "method_not_allowed" });

    const parsed = parseBatchRequest(await request.json().catch(() => null));
    if (!parsed.ok) return response(400, { error: "invalid_request" });

    const actorId = context.userClaims?.id;
    if (typeof actorId !== "string") return response(401, { error: "unauthorized" });

    // Read only this caller's role under the verified JWT and existing own-row RLS.
    // Do not use the service client here: service_role intentionally has no user_roles SELECT grant.
    const { data: role, error: roleError } = await context.supabase.from("user_roles")
      .select("role").eq("user_id", actorId).maybeSingle();
    if (roleError) return response(503, { error: "authorization_unavailable" });
    if (role?.role !== "ADMIN") return response(403, { error: "forbidden" });

    // The server-only service client is available only after current DB role verification.
    const service = context.supabaseAdmin;
    const { data: jobs, error: claimError } = await service.rpc("claim_media_cleanup_jobs", {
      p_batch_size: parsed.batchSize,
    });
    if (claimError || !Array.isArray(jobs)) return response(503, { error: "worker_unavailable" });

    let completed = 0;
    let deferred = 0;
    for (const job of jobs) {
      try {
      const isDestination = job?.media_type === "DESTINATION";
      const isReference = job?.media_type === "REFERENCE";
      const bucket = isDestination ? DESTINATION_BUCKET : isReference ? REFERENCE_BUCKET : null;
      const pathApproved = isDestination
        ? isApprovedObjectPath(job?.object_path)
        : isReference && isApprovedReferenceObjectPath(job?.object_path, job?.owner_type, job?.owner_code);
      if (!job || bucket === null || job.bucket_id !== bucket || !pathApproved
        || typeof job.job_id !== "string" || typeof job.claim_token !== "string") {
        if (job && typeof job.job_id === "string" && typeof job.claim_token === "string") {
          await service.rpc(isReference ? "fail_reference_media_cleanup" : "fail_destination_media_cleanup", {
            p_job_id: job.job_id,
            p_claim_token: job.claim_token,
            p_error_code: "InvalidClaimedJob",
          });
        }
        deferred++;
        continue;
      }

      let removeErrorCode = "StorageRemoveDidNotComplete";
      let removeReturnedError = false;
      let removeResponseValid = false;
      try {
        const removed = await service.storage.from(bucket).remove([job.object_path]);
        if (removed.error === null) {
          removeResponseValid = removeResponseMatchesExactPath(removed.data, bucket, job.object_path);
          removeErrorCode = removeResponseValid ? "StorageRemoveReadbackPending" : "StorageRemoveResponseInvalid";
        } else {
          removeReturnedError = true;
        }
      } catch {
        removeReturnedError = true;
        removeErrorCode = "StorageRemoveTransport";
      }

      // `info(path)` performs GET /object/info/<exact bucket>/<exact path>.
      // Unlike a bounded search listing, its structured NoSuchKey response is
      // an exact-path absence result. Every other error remains retryable.
      let exactState = "UNKNOWN" as ReturnType<typeof exactObjectState>;
      try {
        const infoResult = await service.storage.from(bucket).info(job.object_path);
        exactState = exactObjectState(infoResult);
        const probeEvent = exactProbeLogEvent(job.job_id, infoResult);
        if (exactState === "UNKNOWN") console.warn(JSON.stringify(probeEvent));
        else console.log(JSON.stringify(probeEvent));
      } catch (error) {
        exactState = "UNKNOWN";
        console.warn(JSON.stringify(exactProbeLogEvent(job.job_id, undefined, error)));
      }
      if (!canCompleteCleanupAfterExactProbe(exactState, removeReturnedError, removeResponseValid)) {
        await service.rpc(isReference ? "fail_reference_media_cleanup" : "fail_destination_media_cleanup", {
          p_job_id: job.job_id,
          p_claim_token: job.claim_token,
          p_error_code: safeFailureCode(exactState === "PRESENT" || exactState === "ABSENT"
            ? removeErrorCode : "StorageExactProbeAmbiguous"),
        });
        deferred++;
        continue;
      }

      const { data: accepted, error: completeError } = await service.rpc(
        isReference ? "complete_reference_media_cleanup" : "complete_destination_media_cleanup", {
        p_job_id: job.job_id,
        p_claim_token: job.claim_token,
      });
      if (completeError || accepted !== true) {
        deferred++;
        continue;
      }
      completed++;
      } catch {
        // A single job's transport/runtime failure must not stop the bounded batch.
        if (job && typeof job.job_id === "string" && typeof job.claim_token === "string") {
          try {
            await service.rpc(job?.media_type === "REFERENCE" ? "fail_reference_media_cleanup" : "fail_destination_media_cleanup", {
              p_job_id: job.job_id,
              p_claim_token: job.claim_token,
              p_error_code: "WorkerJobFailure",
            });
          } catch {
            // If persistence is unavailable, the three-minute lease permits safe reclaim.
          }
        }
        deferred++;
      }
    }

    return response(200, { claimed: jobs.length, completed, deferred });
  } catch {
    // Never return or log JWTs, paths, Storage errors, or internal exception text.
    return response(503, { error: "worker_unavailable" });
  }
}));
