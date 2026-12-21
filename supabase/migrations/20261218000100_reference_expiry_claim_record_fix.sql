-- Fixes expiry claiming for abandoned reference ADD/REPLACE operations.
-- The previous function assigned the UUID returned by enqueue_cleanup to a
-- cleanup_jobs composite row variable, raising 22P02 before the transaction
-- could persist EXPIRED state, job, and tombstone.
CREATE OR REPLACE FUNCTION public.claim_reference_media_cleanup_jobs(p_batch_size integer)
RETURNS TABLE(job_id uuid,bucket_id text,object_path text,claim_token uuid,owner_type text,owner_code text)
LANGUAGE plpgsql SECURITY DEFINER SET search_path=''
AS $function$
DECLARE v_owner record; v_operation bandoora_private.reference_media_operations%ROWTYPE;
        v_job bandoora_private.reference_media_cleanup_jobs%ROWTYPE; v_candidate record;
        v_cleanup_job_id uuid;
        v_paths text[] := ARRAY[]::text[]; v_ids uuid[] := ARRAY[]::uuid[];
BEGIN
    IF auth.role() IS DISTINCT FROM 'service_role' THEN RAISE EXCEPTION 'Worker authorization required' USING ERRCODE='42501'; END IF;
    IF p_batch_size IS NULL OR p_batch_size<1 OR p_batch_size>10 THEN RAISE EXCEPTION 'Invalid batch size' USING ERRCODE='22023'; END IF;
    IF NOT EXISTS(SELECT 1 FROM bandoora_private.media_lifecycle_control c WHERE c.singleton AND c.worker_enabled AND c.write_boundary_enforced) THEN RETURN; END IF;
    -- Expiry order is owner -> operation -> version path -> cleanup job.
    FOR v_owner IN SELECT DISTINCT op.owner_type,op.owner_code FROM bandoora_private.reference_media_operations op
        WHERE op.state='UPLOADING' AND op.action IN ('ADD','REPLACE') AND op.expires_at<=pg_catalog.clock_timestamp()
        ORDER BY op.owner_type,op.owner_code LIMIT 25
    LOOP
        IF v_owner.owner_type='REGION' THEN PERFORM 1 FROM public.regions r WHERE r.code=v_owner.owner_code FOR UPDATE;
        ELSE PERFORM 1 FROM public.categories c WHERE c.code=v_owner.owner_code FOR UPDATE; END IF;
        FOR v_operation IN SELECT op.* FROM bandoora_private.reference_media_operations op
            WHERE op.owner_type=v_owner.owner_type AND op.owner_code=v_owner.owner_code
              AND op.state='UPLOADING' AND op.expires_at<=pg_catalog.clock_timestamp()
            ORDER BY op.operation_id FOR UPDATE SKIP LOCKED
        LOOP
            PERFORM bandoora_private.reference_media_lock_path(v_operation.new_object_path);
            IF EXISTS(SELECT 1 FROM public.regions r WHERE r.image_storage_path=v_operation.new_object_path)
               OR EXISTS(SELECT 1 FROM public.categories c WHERE c.image_storage_path=v_operation.new_object_path) THEN
                UPDATE bandoora_private.reference_media_operations SET state='CONFLICTED',updated_at=pg_catalog.now()
                 WHERE operation_id=v_operation.operation_id;
            ELSE
                v_cleanup_job_id:=bandoora_private.reference_media_enqueue_cleanup(
                    v_operation.operation_id,v_operation.owner_type,v_operation.owner_code,v_operation.new_object_path);
                UPDATE bandoora_private.reference_media_operations
                   SET state='EXPIRED',cleanup_job_id=v_cleanup_job_id,updated_at=pg_catalog.now()
                 WHERE operation_id=v_operation.operation_id;
            END IF;
        END LOOP;
    END LOOP;
    FOR v_candidate IN SELECT j.job_id,j.object_path FROM bandoora_private.reference_media_cleanup_jobs j
        WHERE j.attempts<8 AND ((j.state IN ('PENDING','RETRY') AND j.next_attempt_at<=pg_catalog.clock_timestamp())
          OR (j.state='PROCESSING' AND j.lease_until<=pg_catalog.clock_timestamp()))
        ORDER BY j.object_path,j.job_id LIMIT p_batch_size
    LOOP
        v_paths:=pg_catalog.array_append(v_paths,v_candidate.object_path);
        v_ids:=pg_catalog.array_append(v_ids,v_candidate.job_id);
    END LOOP;
    PERFORM bandoora_private.reference_media_lock_paths(v_paths);
    FOR v_candidate IN SELECT j.job_id,j.object_path FROM bandoora_private.reference_media_cleanup_jobs j
        WHERE j.job_id=ANY(COALESCE(v_ids,ARRAY[]::uuid[])) ORDER BY j.object_path,j.job_id
    LOOP
        SELECT * INTO v_job FROM bandoora_private.reference_media_cleanup_jobs j WHERE j.job_id=v_candidate.job_id FOR UPDATE;
        IF NOT FOUND OR v_job.attempts>=8 OR NOT ((v_job.state IN ('PENDING','RETRY') AND v_job.next_attempt_at<=pg_catalog.clock_timestamp())
          OR (v_job.state='PROCESSING' AND v_job.lease_until<=pg_catalog.clock_timestamp())) THEN CONTINUE; END IF;
        IF EXISTS(SELECT 1 FROM public.regions r WHERE r.image_storage_path=v_job.object_path)
           OR EXISTS(SELECT 1 FROM public.categories c WHERE c.image_storage_path=v_job.object_path) THEN
            UPDATE bandoora_private.reference_media_cleanup_jobs SET state='BLOCKED_REFERENCE',claim_token=NULL,lease_until=NULL
             WHERE job_id=v_job.job_id;
            CONTINUE;
        END IF;
        UPDATE bandoora_private.reference_media_cleanup_jobs SET state='PROCESSING',attempts=attempts+1,
            claim_token=pg_catalog.gen_random_uuid(),lease_until=pg_catalog.clock_timestamp()+interval '3 minutes'
         WHERE reference_media_cleanup_jobs.job_id=v_job.job_id
        RETURNING reference_media_cleanup_jobs.job_id,reference_media_cleanup_jobs.bucket_id,
            reference_media_cleanup_jobs.object_path,reference_media_cleanup_jobs.claim_token,
            reference_media_cleanup_jobs.owner_type,reference_media_cleanup_jobs.owner_code
         INTO job_id,bucket_id,object_path,claim_token,owner_type,owner_code;
        RETURN NEXT;
    END LOOP;
    UPDATE bandoora_private.reference_media_cleanup_jobs SET state='FAILED_REVIEW',claim_token=NULL,lease_until=NULL,
        last_error_code=COALESCE(last_error_code,'RetryLimit')
     WHERE attempts>=8 AND state IN ('PENDING','RETRY','PROCESSING')
       AND (state<>'PROCESSING' OR lease_until<=pg_catalog.clock_timestamp());
END;
$function$;
ALTER FUNCTION public.claim_reference_media_cleanup_jobs(integer) OWNER TO postgres;
REVOKE ALL ON FUNCTION public.claim_reference_media_cleanup_jobs(integer) FROM PUBLIC,anon,authenticated,service_role;
GRANT EXECUTE ON FUNCTION public.claim_reference_media_cleanup_jobs(integer) TO service_role;
