-- Phase 2.9.1: reference-media lifecycle for the existing regions/categories
-- image_storage_path columns. PREPARED LOCALLY ONLY; do not deploy without review.
-- Destination-media tables/RPCs remain unchanged. The existing cleanup function
-- is extended through a fair, service-only dispatcher over the two scoped queues.

BEGIN;

DO $preflight$
BEGIN
    IF to_regclass('bandoora_private.media_lifecycle_control') IS NULL
       OR to_regprocedure('bandoora_private.media_assert_admin()') IS NULL
       OR to_regprocedure('public.claim_destination_media_cleanup_jobs(integer)') IS NULL THEN
        RAISE EXCEPTION 'Accepted destination media lifecycle is not installed';
    END IF;
    IF NOT EXISTS (SELECT 1 FROM bandoora_private.media_lifecycle_control AS c WHERE c.singleton) THEN
        RAISE EXCEPTION 'Media lifecycle control row is missing';
    END IF;
    IF EXISTS (SELECT 1 FROM pg_catalog.pg_policy AS p
        WHERE p.polrelid='storage.objects'::regclass AND p.polcmd IN ('w','d','*')) THEN
        RAISE EXCEPTION 'Unreviewed Storage UPDATE/DELETE/ALL policy blocks reference lifecycle migration';
    END IF;
    IF EXISTS (SELECT 1 FROM pg_catalog.pg_policy AS p
        WHERE p.polrelid='storage.objects'::regclass AND p.polcmd='a'
          AND p.polname NOT IN ('bandoora_destination_admin_insert','bandoora_reference_admin_insert')) THEN
        RAISE EXCEPTION 'Unexpected Storage INSERT policy blocks reference lifecycle migration';
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_catalog.pg_policy AS p WHERE p.polrelid='storage.objects'::regclass
        AND p.polname='bandoora_reference_published_read' AND p.polcmd='r')
       OR NOT EXISTS (SELECT 1 FROM pg_catalog.pg_policy AS p WHERE p.polrelid='storage.objects'::regclass
        AND p.polname='bandoora_reference_admin_read' AND p.polcmd='r')
       OR NOT EXISTS (SELECT 1 FROM pg_catalog.pg_policy AS p WHERE p.polrelid='storage.objects'::regclass
        AND p.polname='bandoora_reference_admin_insert' AND p.polcmd='a') THEN
        RAISE EXCEPTION 'Expected reference Storage read/upload policies are missing';
    END IF;
END;
$preflight$;

ALTER TABLE bandoora_private.media_lifecycle_control
    ADD COLUMN last_cleanup_lane text NOT NULL DEFAULT 'DESTINATION'
    CHECK (last_cleanup_lane IN ('DESTINATION','REFERENCE'));

CREATE TABLE bandoora_private.reference_media_operations (
    operation_id uuid PRIMARY KEY,
    actor_user_id uuid NOT NULL,
    owner_type text NOT NULL CHECK (owner_type IN ('REGION','CATEGORY')),
    owner_code text NOT NULL CHECK (owner_code ~ '^[A-Za-z0-9][A-Za-z0-9_-]{0,60}$'),
    action text NOT NULL CHECK (action IN ('ADD','REPLACE','REMOVE')),
    expected_old_path text,
    new_object_path text,
    state text NOT NULL CHECK (state IN ('UPLOADING','COMMITTING','COMMITTED','CONFLICTED','REJECTED','EXPIRED')),
    cleanup_job_id uuid,
    created_at timestamptz NOT NULL DEFAULT pg_catalog.now(),
    updated_at timestamptz NOT NULL DEFAULT pg_catalog.now(),
    expires_at timestamptz NOT NULL,
    CONSTRAINT reference_media_operation_shape CHECK (
        (action='ADD' AND expected_old_path IS NULL AND new_object_path IS NOT NULL)
        OR (action='REPLACE' AND expected_old_path IS NOT NULL AND new_object_path IS NOT NULL)
        OR (action='REMOVE' AND expected_old_path IS NOT NULL AND new_object_path IS NULL)
    ),
    CONSTRAINT reference_media_operation_distinct_paths CHECK (
        expected_old_path IS NULL OR new_object_path IS NULL OR expected_old_path <> new_object_path
    )
);
CREATE UNIQUE INDEX reference_media_active_owner_operation_idx
    ON bandoora_private.reference_media_operations(owner_type,owner_code)
    WHERE state IN ('UPLOADING','COMMITTING') AND action IN ('ADD','REPLACE');
CREATE UNIQUE INDEX reference_media_active_new_path_idx
    ON bandoora_private.reference_media_operations(new_object_path)
    WHERE new_object_path IS NOT NULL AND state IN ('UPLOADING','COMMITTING');

CREATE TABLE bandoora_private.reference_media_cleanup_jobs (
    job_id uuid PRIMARY KEY DEFAULT pg_catalog.gen_random_uuid(),
    operation_id uuid NOT NULL REFERENCES bandoora_private.reference_media_operations(operation_id) ON DELETE RESTRICT,
    owner_type text NOT NULL CHECK (owner_type IN ('REGION','CATEGORY')),
    owner_code text NOT NULL,
    bucket_id text NOT NULL CHECK (bucket_id='bandoora-reference-media'),
    object_path text NOT NULL,
    state text NOT NULL DEFAULT 'PENDING' CHECK (state IN ('PENDING','PROCESSING','RETRY','COMPLETE','FAILED_REVIEW','BLOCKED_REFERENCE')),
    attempts smallint NOT NULL DEFAULT 0 CHECK (attempts BETWEEN 0 AND 8),
    next_attempt_at timestamptz NOT NULL DEFAULT pg_catalog.now(),
    claim_token uuid,
    lease_until timestamptz,
    last_error_code text CHECK (last_error_code IS NULL OR last_error_code ~ '^[A-Za-z][A-Za-z0-9_]{0,63}$'),
    created_at timestamptz NOT NULL DEFAULT pg_catalog.now(),
    completed_at timestamptz,
    UNIQUE(bucket_id,object_path),
    CHECK (owner_code ~ '^[A-Za-z0-9][A-Za-z0-9_-]{0,60}$'),
    -- Active paths created by this lifecycle are JPEG, but existing legacy
    -- pointers may be jpg/jpeg/png/webp and must still be cleanable on replace.
    CHECK (object_path ~ '^(regions|categories)/[A-Za-z0-9][A-Za-z0-9_-]{0,60}/[a-z0-9][a-z0-9_-]{0,60}-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}[.](jpg|jpeg|png|webp)$'),
    CHECK ((owner_type='REGION' AND (pg_catalog.string_to_array(object_path,'/'))[1]='regions')
        OR (owner_type='CATEGORY' AND (pg_catalog.string_to_array(object_path,'/'))[1]='categories')),
    CHECK ((pg_catalog.string_to_array(object_path,'/'))[2]=owner_code),
    CHECK ((state='PROCESSING')=(claim_token IS NOT NULL AND lease_until IS NOT NULL)),
    CHECK ((state='COMPLETE')=(completed_at IS NOT NULL))
);
CREATE INDEX reference_media_cleanup_due_idx
    ON bandoora_private.reference_media_cleanup_jobs(next_attempt_at,created_at)
    WHERE state IN ('PENDING','RETRY','PROCESSING');
CREATE INDEX reference_media_cleanup_owner_idx
    ON bandoora_private.reference_media_cleanup_jobs(owner_type,owner_code,state);

CREATE TABLE bandoora_private.reference_media_tombstones (
    bucket_id text NOT NULL CHECK (bucket_id='bandoora-reference-media'),
    object_path text NOT NULL,
    job_id uuid NOT NULL UNIQUE REFERENCES bandoora_private.reference_media_cleanup_jobs(job_id) ON DELETE RESTRICT,
    tombstoned_at timestamptz NOT NULL DEFAULT pg_catalog.now(),
    PRIMARY KEY(bucket_id,object_path)
);

REVOKE ALL ON TABLE bandoora_private.reference_media_operations,
    bandoora_private.reference_media_cleanup_jobs,
    bandoora_private.reference_media_tombstones FROM PUBLIC,anon,authenticated,service_role;

CREATE OR REPLACE FUNCTION bandoora_private.reference_media_path_valid(
    p_owner_type text,p_owner_code text,p_operation_id uuid,p_path text
) RETURNS boolean
LANGUAGE sql IMMUTABLE SET search_path=''
AS $function$
    SELECT p_owner_type IN ('REGION','CATEGORY')
       AND p_owner_code IS NOT NULL AND p_owner_code ~ '^[A-Za-z0-9][A-Za-z0-9_-]{0,60}$'
       AND p_operation_id IS NOT NULL AND p_path IS NOT NULL
       AND p_path ~ ('^' || CASE p_owner_type WHEN 'REGION' THEN 'regions' ELSE 'categories' END
          || '/' || p_owner_code || '/[a-z0-9][a-z0-9_-]{0,60}-' || p_operation_id::text || '[.]jpg$');
$function$;
ALTER FUNCTION bandoora_private.reference_media_path_valid(text,text,uuid,text) OWNER TO postgres;

CREATE OR REPLACE FUNCTION bandoora_private.reference_media_lock_path(p_path text)
RETURNS void LANGUAGE sql VOLATILE SECURITY DEFINER SET search_path=''
AS $function$
    SELECT pg_catalog.pg_advisory_xact_lock(pg_catalog.hashtextextended('bandoora-reference-media|' || p_path,0));
$function$;
ALTER FUNCTION bandoora_private.reference_media_lock_path(text) OWNER TO postgres;

CREATE OR REPLACE FUNCTION bandoora_private.reference_media_lock_paths(p_paths text[])
RETURNS void LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path=''
AS $function$
DECLARE v_path text;
BEGIN
    FOR v_path IN SELECT DISTINCT u.path FROM pg_catalog.unnest(p_paths) AS u(path)
        WHERE u.path IS NOT NULL ORDER BY u.path
    LOOP PERFORM bandoora_private.reference_media_lock_path(v_path); END LOOP;
END;
$function$;
ALTER FUNCTION bandoora_private.reference_media_lock_paths(text[]) OWNER TO postgres;

CREATE OR REPLACE FUNCTION bandoora_private.reference_media_enqueue_cleanup(
    p_operation_id uuid,p_owner_type text,p_owner_code text,p_path text
) RETURNS uuid
LANGUAGE plpgsql SECURITY DEFINER SET search_path=''
AS $function$
DECLARE v_job uuid; v_prefix text;
BEGIN
    IF p_operation_id IS NULL OR p_owner_type IS NULL OR p_owner_type NOT IN ('REGION','CATEGORY')
       OR p_owner_code IS NULL OR p_path IS NULL THEN
        RAISE EXCEPTION 'Reference cleanup identity required' USING ERRCODE='22023';
    END IF;
    SELECT CASE p_owner_type WHEN 'REGION' THEN 'regions' ELSE 'categories' END INTO v_prefix;
    IF pg_catalog.cardinality(pg_catalog.string_to_array(p_path,'/'))<>3
       OR (pg_catalog.string_to_array(p_path,'/'))[1] IS DISTINCT FROM v_prefix
       OR (pg_catalog.string_to_array(p_path,'/'))[2] IS DISTINCT FROM p_owner_code THEN
        RAISE EXCEPTION 'Reference cleanup path does not match owner' USING ERRCODE='22023';
    END IF;
    PERFORM bandoora_private.reference_media_lock_path(p_path);
    IF EXISTS (SELECT 1 FROM public.regions AS r WHERE r.image_storage_path=p_path)
       OR EXISTS (SELECT 1 FROM public.categories AS c WHERE c.image_storage_path=p_path) THEN
        RAISE EXCEPTION 'Referenced object cannot be queued for cleanup' USING ERRCODE='23514';
    END IF;
    SELECT j.job_id INTO v_job FROM bandoora_private.reference_media_cleanup_jobs AS j
     WHERE j.bucket_id='bandoora-reference-media' AND j.object_path=p_path FOR UPDATE;
    IF v_job IS NOT NULL THEN
        IF NOT EXISTS (SELECT 1 FROM bandoora_private.reference_media_cleanup_jobs AS j
            WHERE j.job_id=v_job AND j.owner_type=p_owner_type AND j.owner_code=p_owner_code) THEN
            RAISE EXCEPTION 'Existing cleanup path ownership mismatch' USING ERRCODE='23514';
        END IF;
        RETURN v_job;
    END IF;
    IF NOT EXISTS (SELECT 1 FROM bandoora_private.reference_media_operations AS op
        WHERE op.operation_id=p_operation_id AND op.owner_type=p_owner_type AND op.owner_code=p_owner_code
          AND p_path IN (op.expected_old_path,op.new_object_path)) THEN
        RAISE EXCEPTION 'Cleanup path is not registered to the operation' USING ERRCODE='42501';
    END IF;
    INSERT INTO bandoora_private.reference_media_cleanup_jobs(operation_id,owner_type,owner_code,bucket_id,object_path)
    VALUES(p_operation_id,p_owner_type,p_owner_code,'bandoora-reference-media',p_path) RETURNING job_id INTO v_job;
    INSERT INTO bandoora_private.reference_media_tombstones(bucket_id,object_path,job_id)
    VALUES('bandoora-reference-media',p_path,v_job);
    RETURN v_job;
END;
$function$;
ALTER FUNCTION bandoora_private.reference_media_enqueue_cleanup(uuid,text,text,text) OWNER TO postgres;

CREATE OR REPLACE FUNCTION bandoora_private.reference_media_upload_is_active(p_path text)
RETURNS boolean LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path=''
AS $function$
DECLARE v_actor uuid := auth.uid();
BEGIN
    IF v_actor IS NULL OR p_path IS NULL THEN RETURN false; END IF;
    IF NOT EXISTS (SELECT 1 FROM public.user_roles AS ur WHERE ur.user_id=v_actor AND ur.role='ADMIN') THEN RETURN false; END IF;
    PERFORM bandoora_private.reference_media_lock_path(p_path);
    RETURN EXISTS (SELECT 1 FROM bandoora_private.reference_media_operations AS op
        WHERE op.actor_user_id=v_actor AND op.action IN ('ADD','REPLACE') AND op.state='UPLOADING'
          AND op.expires_at>pg_catalog.clock_timestamp() AND op.new_object_path=p_path
          AND bandoora_private.reference_media_path_valid(op.owner_type,op.owner_code,op.operation_id,p_path))
       AND NOT EXISTS (SELECT 1 FROM bandoora_private.reference_media_tombstones AS t
          WHERE t.bucket_id='bandoora-reference-media' AND t.object_path=p_path);
END;
$function$;
ALTER FUNCTION bandoora_private.reference_media_upload_is_active(text) OWNER TO postgres;

CREATE OR REPLACE FUNCTION bandoora_private.reference_media_require_registered_object()
RETURNS trigger LANGUAGE plpgsql SECURITY DEFINER SET search_path=''
AS $function$
DECLARE v_type text; v_code text; v_operation uuid; v_old text; v_state text;
        v_new text := NEW.image_storage_path; v_prefix text;
BEGIN
    v_type := CASE TG_TABLE_NAME WHEN 'regions' THEN 'REGION' WHEN 'categories' THEN 'CATEGORY' ELSE NULL END;
    v_prefix := CASE v_type WHEN 'REGION' THEN 'regions' WHEN 'CATEGORY' THEN 'categories' ELSE NULL END;
    IF v_type IS NULL THEN RAISE EXCEPTION 'Unsupported reference media owner' USING ERRCODE='22023'; END IF;
    v_code := NEW.code;
    v_old := CASE WHEN TG_OP='UPDATE' THEN OLD.image_storage_path ELSE NULL END;
    IF TG_OP='INSERT' AND v_new IS NULL THEN RETURN NEW; END IF;
    IF TG_OP='UPDATE' AND NEW.image_storage_path IS NOT DISTINCT FROM OLD.image_storage_path THEN RETURN NEW; END IF;
    IF v_new IS NOT NULL AND (
        pg_catalog.cardinality(pg_catalog.string_to_array(v_new,'/'))<>3
        OR (pg_catalog.string_to_array(v_new,'/'))[1] IS DISTINCT FROM v_prefix
        OR (pg_catalog.string_to_array(v_new,'/'))[2] IS DISTINCT FROM v_code
    ) THEN RAISE EXCEPTION 'Reference image path ownership mismatch' USING ERRCODE='23514'; END IF;
    IF v_old IS NOT NULL THEN PERFORM bandoora_private.reference_media_lock_path(v_old); END IF;
    IF v_new IS NOT NULL THEN PERFORM bandoora_private.reference_media_lock_path(v_new); END IF;
    IF v_new IS NOT NULL AND EXISTS (SELECT 1 FROM bandoora_private.reference_media_tombstones AS t
        WHERE t.bucket_id='bandoora-reference-media' AND t.object_path=v_new) THEN
        RAISE EXCEPTION 'Tombstoned reference media path cannot be reused' USING ERRCODE='23514';
    END IF;
    SELECT op.operation_id,op.state INTO v_operation,v_state
      FROM bandoora_private.reference_media_operations AS op
     WHERE op.actor_user_id=auth.uid() AND op.owner_type=v_type AND op.owner_code=v_code
       AND op.state='COMMITTING' AND op.expected_old_path IS NOT DISTINCT FROM v_old
       AND op.new_object_path IS NOT DISTINCT FROM v_new
       AND ((v_new IS NOT NULL AND op.action IN ('ADD','REPLACE')) OR (v_new IS NULL AND op.action='REMOVE'))
     ORDER BY op.created_at DESC LIMIT 1;
    IF v_operation IS NULL THEN RAISE EXCEPTION 'Reference image pointer requires a registered Admin operation' USING ERRCODE='42501'; END IF;
    IF v_new IS NOT NULL AND NOT EXISTS (
        SELECT 1 FROM storage.objects AS o WHERE o.bucket_id='bandoora-reference-media' AND o.name=v_new
          AND (pg_catalog.lower(o.metadata->>'mimetype')='image/jpeg')
          AND (o.metadata->>'size') ~ '^[0-9]+$'
          AND (o.metadata->>'size')::bigint BETWEEN 1 AND 4194304
    ) THEN RAISE EXCEPTION 'Verified JPEG object required before reference commit' USING ERRCODE='23514'; END IF;
    RETURN NEW;
END;
$function$;
ALTER FUNCTION bandoora_private.reference_media_require_registered_object() OWNER TO postgres;
DROP TRIGGER IF EXISTS regions_require_reference_object ON public.regions;
DROP TRIGGER IF EXISTS categories_require_reference_object ON public.categories;
CREATE TRIGGER regions_require_reference_object BEFORE INSERT OR UPDATE OF image_storage_path ON public.regions
    FOR EACH ROW EXECUTE FUNCTION bandoora_private.reference_media_require_registered_object();
CREATE TRIGGER categories_require_reference_object BEFORE INSERT OR UPDATE OF image_storage_path ON public.categories
    FOR EACH ROW EXECUTE FUNCTION bandoora_private.reference_media_require_registered_object();

CREATE OR REPLACE FUNCTION public.begin_reference_media_operation(
    p_operation_id uuid,p_owner_type text,p_owner_code text,p_action text,p_expected_old_path text DEFAULT NULL
) RETURNS jsonb LANGUAGE plpgsql SECURITY DEFINER SET search_path=''
AS $function$
DECLARE v_actor uuid := bandoora_private.media_assert_admin(); v_slug text; v_current text;
        v_existing bandoora_private.reference_media_operations%ROWTYPE; v_path text; v_state text;
BEGIN
    IF p_operation_id IS NULL OR p_owner_type IS NULL OR p_owner_type NOT IN ('REGION','CATEGORY')
       OR p_owner_code IS NULL OR p_action IS NULL OR p_action NOT IN ('ADD','REPLACE')
       OR (p_action='ADD' AND p_expected_old_path IS NOT NULL)
       OR (p_action='REPLACE' AND p_expected_old_path IS NULL) THEN
        RAISE EXCEPTION 'Invalid reference media operation parameters' USING ERRCODE='22023';
    END IF;
    SELECT op.owner_type,op.owner_code INTO v_existing.owner_type,v_existing.owner_code
      FROM bandoora_private.reference_media_operations AS op WHERE op.operation_id=p_operation_id;
    IF FOUND THEN
        IF v_existing.owner_type='REGION' THEN
            PERFORM 1 FROM public.regions AS r WHERE r.code=v_existing.owner_code FOR UPDATE;
        ELSE PERFORM 1 FROM public.categories AS c WHERE c.code=v_existing.owner_code FOR UPDATE; END IF;
        SELECT * INTO v_existing FROM bandoora_private.reference_media_operations AS op
         WHERE op.operation_id=p_operation_id FOR UPDATE;
        IF v_existing.actor_user_id IS DISTINCT FROM v_actor THEN RAISE EXCEPTION 'Operation owner mismatch' USING ERRCODE='42501'; END IF;
        IF v_existing.owner_type IS DISTINCT FROM p_owner_type OR v_existing.owner_code IS DISTINCT FROM p_owner_code
           OR v_existing.action IS DISTINCT FROM p_action OR v_existing.expected_old_path IS DISTINCT FROM p_expected_old_path THEN
            RAISE EXCEPTION 'Operation identity mismatch' USING ERRCODE='22023';
        END IF;
        RETURN pg_catalog.jsonb_build_object('state',v_existing.state,'object_path',v_existing.new_object_path,
          'cleanup_job_id',v_existing.cleanup_job_id);
    END IF;
    IF p_owner_type='REGION' THEN
        SELECT r.slug,r.image_storage_path INTO v_slug,v_current FROM public.regions AS r
         WHERE r.code=p_owner_code FOR UPDATE;
    ELSE
        SELECT c.slug,c.image_storage_path INTO v_slug,v_current FROM public.categories AS c
         WHERE c.code=p_owner_code FOR UPDATE;
    END IF;
    IF NOT FOUND THEN RAISE EXCEPTION 'Reference owner not found' USING ERRCODE='P0002'; END IF;
    IF v_slug !~ '^[a-z0-9][a-z0-9-]{0,60}$' THEN RAISE EXCEPTION 'Reference slug invalid' USING ERRCODE='23514'; END IF;
    v_path := (CASE p_owner_type WHEN 'REGION' THEN 'regions' ELSE 'categories' END) || '/' || p_owner_code || '/' || v_slug || '-' || p_operation_id::text || '.jpg';
    v_state := CASE WHEN EXISTS (SELECT 1 FROM bandoora_private.reference_media_operations AS op
                    WHERE op.owner_type=p_owner_type AND op.owner_code=p_owner_code AND op.state IN ('UPLOADING','COMMITTING'))
                    OR (p_action='ADD' AND v_current IS NOT NULL)
                    OR (p_action='REPLACE' AND (v_current IS NULL OR v_current IS DISTINCT FROM p_expected_old_path))
             THEN 'CONFLICTED' ELSE 'UPLOADING' END;
    INSERT INTO bandoora_private.reference_media_operations(
        operation_id,actor_user_id,owner_type,owner_code,action,expected_old_path,new_object_path,state,expires_at)
    VALUES(p_operation_id,v_actor,p_owner_type,p_owner_code,p_action,p_expected_old_path,v_path,v_state,
        pg_catalog.clock_timestamp()+interval '30 minutes');
    PERFORM bandoora_private.reference_media_lock_path(v_path);
    IF EXISTS (SELECT 1 FROM bandoora_private.reference_media_tombstones AS t
        WHERE t.bucket_id='bandoora-reference-media' AND t.object_path=v_path) THEN
        UPDATE bandoora_private.reference_media_operations SET state='CONFLICTED',updated_at=pg_catalog.now()
         WHERE operation_id=p_operation_id;
        v_state := 'CONFLICTED';
    END IF;
    RETURN pg_catalog.jsonb_build_object('state',v_state,'object_path',CASE WHEN v_state='UPLOADING' THEN v_path ELSE NULL END,
        'operation_id',p_operation_id);
END;
$function$;
ALTER FUNCTION public.begin_reference_media_operation(uuid,text,text,text,text) OWNER TO postgres;

CREATE OR REPLACE FUNCTION public.finish_reference_media_operation(p_operation_id uuid)
RETURNS jsonb LANGUAGE plpgsql SECURITY DEFINER SET search_path=''
AS $function$
DECLARE v_actor uuid := bandoora_private.media_assert_admin(); v_type text; v_code text; v_slug text; v_current text;
        v_op bandoora_private.reference_media_operations%ROWTYPE; v_job uuid; v_prefix text;
BEGIN
    IF p_operation_id IS NULL THEN RAISE EXCEPTION 'Operation id required' USING ERRCODE='22023'; END IF;
    SELECT op.owner_type,op.owner_code INTO v_type,v_code FROM bandoora_private.reference_media_operations AS op
     WHERE op.operation_id=p_operation_id;
    IF NOT FOUND THEN RETURN pg_catalog.jsonb_build_object('state','NOT_FOUND'); END IF;
    IF v_type='REGION' THEN SELECT r.slug,r.image_storage_path INTO v_slug,v_current FROM public.regions AS r WHERE r.code=v_code FOR UPDATE;
    ELSE SELECT c.slug,c.image_storage_path INTO v_slug,v_current FROM public.categories AS c WHERE c.code=v_code FOR UPDATE; END IF;
    SELECT * INTO v_op FROM bandoora_private.reference_media_operations AS op WHERE op.operation_id=p_operation_id FOR UPDATE;
    IF v_op.actor_user_id IS DISTINCT FROM v_actor THEN RAISE EXCEPTION 'Operation owner mismatch' USING ERRCODE='42501'; END IF;
    IF v_op.state<>'UPLOADING' THEN RETURN pg_catalog.jsonb_build_object('state',v_op.state,'object_path',v_op.new_object_path,'cleanup_job_id',v_op.cleanup_job_id); END IF;
    PERFORM bandoora_private.reference_media_lock_paths(ARRAY[v_op.expected_old_path,v_op.new_object_path]);
    IF v_current IS DISTINCT FROM v_op.expected_old_path THEN
        IF EXISTS (SELECT 1 FROM storage.objects AS o WHERE o.bucket_id='bandoora-reference-media' AND o.name=v_op.new_object_path) THEN
            v_job := bandoora_private.reference_media_enqueue_cleanup(p_operation_id,v_type,v_code,v_op.new_object_path);
        END IF;
        UPDATE bandoora_private.reference_media_operations SET state='CONFLICTED',cleanup_job_id=v_job,updated_at=pg_catalog.now()
         WHERE operation_id=p_operation_id;
        RETURN pg_catalog.jsonb_build_object('state','CONFLICT','cleanup_job_id',v_job);
    END IF;
    IF v_op.expires_at<=pg_catalog.clock_timestamp() THEN
        IF EXISTS (SELECT 1 FROM storage.objects AS o WHERE o.bucket_id='bandoora-reference-media' AND o.name=v_op.new_object_path) THEN
            v_job := bandoora_private.reference_media_enqueue_cleanup(p_operation_id,v_type,v_code,v_op.new_object_path);
        END IF;
        UPDATE bandoora_private.reference_media_operations SET state='EXPIRED',cleanup_job_id=v_job,updated_at=pg_catalog.now()
         WHERE operation_id=p_operation_id;
        RETURN pg_catalog.jsonb_build_object('state','EXPIRED','cleanup_job_id',v_job);
    END IF;
    IF NOT EXISTS (SELECT 1 FROM storage.objects AS o WHERE o.bucket_id='bandoora-reference-media'
        AND o.name=v_op.new_object_path AND pg_catalog.lower(o.metadata->>'mimetype')='image/jpeg'
        AND (o.metadata->>'size') ~ '^[0-9]+$' AND (o.metadata->>'size')::bigint BETWEEN 1 AND 4194304) THEN
        RETURN pg_catalog.jsonb_build_object('state','OBJECT_NOT_CONFIRMED');
    END IF;
    UPDATE bandoora_private.reference_media_operations SET state='COMMITTING',updated_at=pg_catalog.now()
     WHERE operation_id=p_operation_id;
    IF v_type='REGION' THEN UPDATE public.regions SET image_storage_path=v_op.new_object_path,updated_at=pg_catalog.now() WHERE code=v_code;
    ELSE UPDATE public.categories SET image_storage_path=v_op.new_object_path,updated_at=pg_catalog.now() WHERE code=v_code; END IF;
    IF v_op.expected_old_path IS NOT NULL THEN
        v_job := bandoora_private.reference_media_enqueue_cleanup(p_operation_id,v_type,v_code,v_op.expected_old_path);
    END IF;
    UPDATE bandoora_private.reference_media_operations SET state='COMMITTED',cleanup_job_id=v_job,updated_at=pg_catalog.now()
     WHERE operation_id=p_operation_id;
    RETURN pg_catalog.jsonb_build_object('state','COMMITTED','object_path',v_op.new_object_path,'cleanup_job_id',v_job);
END;
$function$;
ALTER FUNCTION public.finish_reference_media_operation(uuid) OWNER TO postgres;

CREATE OR REPLACE FUNCTION public.remove_reference_media(
    p_operation_id uuid,p_owner_type text,p_owner_code text,p_expected_old_path text
) RETURNS jsonb LANGUAGE plpgsql SECURITY DEFINER SET search_path=''
AS $function$
DECLARE v_actor uuid := bandoora_private.media_assert_admin(); v_current text; v_op bandoora_private.reference_media_operations%ROWTYPE; v_job uuid;
BEGIN
    IF p_operation_id IS NULL OR p_owner_type IS NULL OR p_owner_type NOT IN ('REGION','CATEGORY')
       OR p_owner_code IS NULL OR p_expected_old_path IS NULL THEN
        RAISE EXCEPTION 'Invalid reference removal parameters' USING ERRCODE='22023';
    END IF;
    SELECT op.owner_type,op.owner_code INTO v_op.owner_type,v_op.owner_code FROM bandoora_private.reference_media_operations AS op
     WHERE op.operation_id=p_operation_id;
    IF FOUND THEN
        IF v_op.owner_type='REGION' THEN PERFORM 1 FROM public.regions r WHERE r.code=v_op.owner_code FOR UPDATE;
        ELSE PERFORM 1 FROM public.categories c WHERE c.code=v_op.owner_code FOR UPDATE; END IF;
        SELECT * INTO v_op FROM bandoora_private.reference_media_operations AS op WHERE op.operation_id=p_operation_id FOR UPDATE;
        IF v_op.actor_user_id IS DISTINCT FROM v_actor THEN RAISE EXCEPTION 'Operation owner mismatch' USING ERRCODE='42501'; END IF;
        IF v_op.owner_type IS DISTINCT FROM p_owner_type OR v_op.owner_code IS DISTINCT FROM p_owner_code
           OR v_op.action IS DISTINCT FROM 'REMOVE' OR v_op.expected_old_path IS DISTINCT FROM p_expected_old_path THEN
            RAISE EXCEPTION 'Operation identity mismatch' USING ERRCODE='22023';
        END IF;
        RETURN pg_catalog.jsonb_build_object('state',v_op.state,'cleanup_job_id',v_op.cleanup_job_id);
    END IF;
    IF p_owner_type='REGION' THEN SELECT r.image_storage_path INTO v_current FROM public.regions r WHERE r.code=p_owner_code FOR UPDATE;
    ELSE SELECT c.image_storage_path INTO v_current FROM public.categories c WHERE c.code=p_owner_code FOR UPDATE; END IF;
    IF NOT FOUND THEN RAISE EXCEPTION 'Reference owner not found' USING ERRCODE='P0002'; END IF;
    IF v_current IS DISTINCT FROM p_expected_old_path
       OR EXISTS (SELECT 1 FROM bandoora_private.reference_media_operations AS op
          WHERE op.owner_type=p_owner_type AND op.owner_code=p_owner_code AND op.state IN ('UPLOADING','COMMITTING')) THEN
        INSERT INTO bandoora_private.reference_media_operations(operation_id,actor_user_id,owner_type,owner_code,action,
            expected_old_path,state,expires_at)
        VALUES(p_operation_id,v_actor,p_owner_type,p_owner_code,'REMOVE',p_expected_old_path,'CONFLICTED',pg_catalog.now()+interval '30 minutes');
        RETURN pg_catalog.jsonb_build_object('state','CONFLICT');
    END IF;
    INSERT INTO bandoora_private.reference_media_operations(operation_id,actor_user_id,owner_type,owner_code,action,
        expected_old_path,state,expires_at)
    VALUES(p_operation_id,v_actor,p_owner_type,p_owner_code,'REMOVE',p_expected_old_path,'COMMITTING',pg_catalog.now()+interval '30 minutes');
    PERFORM bandoora_private.reference_media_lock_path(p_expected_old_path);
    IF p_owner_type='REGION' THEN UPDATE public.regions SET image_storage_path=NULL,updated_at=pg_catalog.now() WHERE code=p_owner_code;
    ELSE UPDATE public.categories SET image_storage_path=NULL,updated_at=pg_catalog.now() WHERE code=p_owner_code; END IF;
    v_job := bandoora_private.reference_media_enqueue_cleanup(p_operation_id,p_owner_type,p_owner_code,p_expected_old_path);
    UPDATE bandoora_private.reference_media_operations SET state='COMMITTED',cleanup_job_id=v_job,updated_at=pg_catalog.now()
     WHERE operation_id=p_operation_id;
    RETURN pg_catalog.jsonb_build_object('state','COMMITTED','cleanup_job_id',v_job);
END;
$function$;
ALTER FUNCTION public.remove_reference_media(uuid,text,text,text) OWNER TO postgres;

CREATE OR REPLACE FUNCTION public.get_reference_media_operation(p_operation_id uuid)
RETURNS jsonb LANGUAGE plpgsql SECURITY DEFINER SET search_path=''
AS $function$
DECLARE v_actor uuid := bandoora_private.media_assert_admin(); v_op bandoora_private.reference_media_operations%ROWTYPE;
BEGIN
    IF p_operation_id IS NULL THEN RAISE EXCEPTION 'Operation id required' USING ERRCODE='22023'; END IF;
    SELECT * INTO v_op FROM bandoora_private.reference_media_operations AS op
     WHERE op.operation_id=p_operation_id AND op.actor_user_id=v_actor;
    IF NOT FOUND THEN RETURN pg_catalog.jsonb_build_object('state','NOT_FOUND'); END IF;
    RETURN pg_catalog.jsonb_build_object('operation_id',v_op.operation_id,'owner_type',v_op.owner_type,
      'owner_code',v_op.owner_code,'action',v_op.action,'state',v_op.state,'object_path',v_op.new_object_path,
      'expected_old_path',v_op.expected_old_path,'cleanup_job_id',v_op.cleanup_job_id);
END;
$function$;
ALTER FUNCTION public.get_reference_media_operation(uuid) OWNER TO postgres;

CREATE OR REPLACE FUNCTION public.reference_media_cleanup_status(p_owner_type text,p_owner_code text)
RETURNS jsonb LANGUAGE plpgsql SECURITY DEFINER SET search_path=''
AS $function$
DECLARE v_actor uuid := bandoora_private.media_assert_admin(); v_jobs jsonb;
BEGIN
    IF p_owner_type IS NULL OR p_owner_type NOT IN ('REGION','CATEGORY') OR p_owner_code IS NULL THEN
        RAISE EXCEPTION 'Owner identity required' USING ERRCODE='22023';
    END IF;
    IF p_owner_type='REGION' AND NOT EXISTS(SELECT 1 FROM public.regions r WHERE r.code=p_owner_code)
       OR p_owner_type='CATEGORY' AND NOT EXISTS(SELECT 1 FROM public.categories c WHERE c.code=p_owner_code) THEN
        RAISE EXCEPTION 'Reference owner not found' USING ERRCODE='P0002';
    END IF;
    SELECT COALESCE(pg_catalog.jsonb_agg(pg_catalog.jsonb_build_object('job_id',j.job_id,'state',j.state,
        'attempts',j.attempts,'last_error_code',j.last_error_code) ORDER BY j.created_at DESC),'[]'::jsonb)
      INTO v_jobs FROM bandoora_private.reference_media_cleanup_jobs AS j
     WHERE j.owner_type=p_owner_type AND j.owner_code=p_owner_code AND j.state<>'COMPLETE';
    RETURN pg_catalog.jsonb_build_object('owner_type',p_owner_type,'owner_code',p_owner_code,'jobs',v_jobs,
        'pending_count',pg_catalog.jsonb_array_length(v_jobs));
END;
$function$;
ALTER FUNCTION public.reference_media_cleanup_status(text,text) OWNER TO postgres;

CREATE OR REPLACE FUNCTION public.retry_reference_media_cleanup(p_job_id uuid)
RETURNS jsonb LANGUAGE plpgsql SECURITY DEFINER SET search_path=''
AS $function$
DECLARE v_actor uuid := bandoora_private.media_assert_admin(); v_path text; v_job bandoora_private.reference_media_cleanup_jobs%ROWTYPE;
BEGIN
    IF p_job_id IS NULL THEN RAISE EXCEPTION 'Job id required' USING ERRCODE='22023'; END IF;
    SELECT j.object_path INTO v_path FROM bandoora_private.reference_media_cleanup_jobs AS j WHERE j.job_id=p_job_id;
    IF NOT FOUND THEN RETURN pg_catalog.jsonb_build_object('state','NOT_FOUND'); END IF;
    PERFORM bandoora_private.reference_media_lock_path(v_path);
    SELECT * INTO v_job FROM bandoora_private.reference_media_cleanup_jobs AS j WHERE j.job_id=p_job_id FOR UPDATE;
    IF v_job.state='COMPLETE' THEN RETURN pg_catalog.jsonb_build_object('state','COMPLETE'); END IF;
    IF EXISTS(SELECT 1 FROM public.regions r WHERE r.image_storage_path=v_path)
       OR EXISTS(SELECT 1 FROM public.categories c WHERE c.image_storage_path=v_path) THEN
        UPDATE bandoora_private.reference_media_cleanup_jobs SET state='BLOCKED_REFERENCE',claim_token=NULL,lease_until=NULL
         WHERE job_id=p_job_id;
        RETURN pg_catalog.jsonb_build_object('state','BLOCKED_REFERENCE');
    END IF;
    IF v_job.state='PROCESSING' AND v_job.lease_until>pg_catalog.clock_timestamp() THEN
        RETURN pg_catalog.jsonb_build_object('state','PROCESSING');
    END IF;
    IF v_job.state NOT IN ('RETRY','FAILED_REVIEW','PENDING','PROCESSING') THEN
        RETURN pg_catalog.jsonb_build_object('state',v_job.state);
    END IF;
    UPDATE bandoora_private.reference_media_cleanup_jobs SET state='PENDING',next_attempt_at=pg_catalog.now(),
        claim_token=NULL,lease_until=NULL,last_error_code=NULL WHERE job_id=p_job_id;
    RETURN pg_catalog.jsonb_build_object('state','PENDING');
END;
$function$;
ALTER FUNCTION public.retry_reference_media_cleanup(uuid) OWNER TO postgres;

CREATE OR REPLACE FUNCTION public.claim_reference_media_cleanup_jobs(p_batch_size integer)
RETURNS TABLE(job_id uuid,bucket_id text,object_path text,claim_token uuid,owner_type text,owner_code text)
LANGUAGE plpgsql SECURITY DEFINER SET search_path=''
AS $function$
DECLARE v_owner record; v_operation bandoora_private.reference_media_operations%ROWTYPE;
        v_job bandoora_private.reference_media_cleanup_jobs%ROWTYPE; v_candidate record;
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
                v_job:=bandoora_private.reference_media_enqueue_cleanup(v_operation.operation_id,v_operation.owner_type,v_operation.owner_code,v_operation.new_object_path);
                UPDATE bandoora_private.reference_media_operations SET state='EXPIRED',cleanup_job_id=v_job,updated_at=pg_catalog.now()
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

CREATE OR REPLACE FUNCTION public.complete_reference_media_cleanup(p_job_id uuid,p_claim_token uuid)
RETURNS boolean LANGUAGE plpgsql SECURITY DEFINER SET search_path=''
AS $function$
DECLARE v_path text;
BEGIN
    IF auth.role() IS DISTINCT FROM 'service_role' THEN RAISE EXCEPTION 'Worker authorization required' USING ERRCODE='42501'; END IF;
    IF p_job_id IS NULL OR p_claim_token IS NULL THEN RAISE EXCEPTION 'Job and claim token required' USING ERRCODE='22023'; END IF;
    SELECT j.object_path INTO v_path FROM bandoora_private.reference_media_cleanup_jobs j WHERE j.job_id=p_job_id;
    IF NOT FOUND THEN RETURN false; END IF;
    PERFORM bandoora_private.reference_media_lock_path(v_path);
    PERFORM 1 FROM bandoora_private.reference_media_cleanup_jobs j WHERE j.job_id=p_job_id
      AND j.state='PROCESSING' AND j.claim_token=p_claim_token AND j.lease_until>pg_catalog.clock_timestamp() FOR UPDATE;
    IF NOT FOUND THEN RETURN false; END IF;
    IF EXISTS(SELECT 1 FROM public.regions r WHERE r.image_storage_path=v_path)
       OR EXISTS(SELECT 1 FROM public.categories c WHERE c.image_storage_path=v_path) THEN
        UPDATE bandoora_private.reference_media_cleanup_jobs SET state='BLOCKED_REFERENCE',claim_token=NULL,lease_until=NULL
         WHERE job_id=p_job_id;
        RETURN false;
    END IF;
    UPDATE bandoora_private.reference_media_cleanup_jobs SET state='COMPLETE',completed_at=pg_catalog.now(),
        claim_token=NULL,lease_until=NULL,last_error_code=NULL WHERE job_id=p_job_id;
    RETURN true;
END;
$function$;
ALTER FUNCTION public.complete_reference_media_cleanup(uuid,uuid) OWNER TO postgres;

CREATE OR REPLACE FUNCTION public.fail_reference_media_cleanup(p_job_id uuid,p_claim_token uuid,p_error_code text)
RETURNS text LANGUAGE plpgsql SECURITY DEFINER SET search_path=''
AS $function$
DECLARE v_path text; v_state text;
BEGIN
    IF auth.role() IS DISTINCT FROM 'service_role' THEN RAISE EXCEPTION 'Worker authorization required' USING ERRCODE='42501'; END IF;
    IF p_job_id IS NULL OR p_claim_token IS NULL THEN RAISE EXCEPTION 'Job and claim token required' USING ERRCODE='22023'; END IF;
    IF p_error_code IS NULL OR p_error_code !~ '^[A-Za-z][A-Za-z0-9_]{0,63}$' THEN p_error_code:='StorageFailure'; END IF;
    SELECT j.object_path INTO v_path FROM bandoora_private.reference_media_cleanup_jobs j WHERE j.job_id=p_job_id;
    IF NOT FOUND THEN RETURN 'STALE_CLAIM'; END IF;
    PERFORM bandoora_private.reference_media_lock_path(v_path);
    UPDATE bandoora_private.reference_media_cleanup_jobs j
       SET state=CASE WHEN j.attempts>=8 THEN 'FAILED_REVIEW' ELSE 'RETRY' END,
           next_attempt_at=pg_catalog.clock_timestamp()+pg_catalog.make_interval(mins=>LEAST(360,(2^LEAST(j.attempts,8))::integer)),
           claim_token=NULL,lease_until=NULL,last_error_code=p_error_code
     WHERE j.job_id=p_job_id AND j.state='PROCESSING' AND j.claim_token=p_claim_token
       AND j.lease_until>pg_catalog.clock_timestamp() RETURNING j.state INTO v_state;
    RETURN COALESCE(v_state,'STALE_CLAIM');
END;
$function$;
ALTER FUNCTION public.fail_reference_media_cleanup(uuid,uuid,text) OWNER TO postgres;

CREATE OR REPLACE FUNCTION public.claim_media_cleanup_jobs(p_batch_size integer)
RETURNS TABLE(media_type text,owner_type text,owner_code text,job_id uuid,bucket_id text,object_path text,claim_token uuid)
LANGUAGE plpgsql SECURITY DEFINER SET search_path=''
AS $function$
DECLARE v_last text; v_first text; v_count integer;
BEGIN
    IF auth.role() IS DISTINCT FROM 'service_role' THEN RAISE EXCEPTION 'Worker authorization required' USING ERRCODE='42501'; END IF;
    IF p_batch_size IS NULL OR p_batch_size<1 OR p_batch_size>10 THEN RAISE EXCEPTION 'Invalid batch size' USING ERRCODE='22023'; END IF;
    SELECT c.last_cleanup_lane INTO v_last FROM bandoora_private.media_lifecycle_control c WHERE c.singleton FOR UPDATE;
    IF NOT FOUND OR NOT EXISTS(SELECT 1 FROM bandoora_private.media_lifecycle_control c
        WHERE c.singleton AND c.worker_enabled AND c.write_boundary_enforced) THEN RETURN; END IF;
    v_first:=CASE v_last WHEN 'DESTINATION' THEN 'REFERENCE' ELSE 'DESTINATION' END;
    UPDATE bandoora_private.media_lifecycle_control SET last_cleanup_lane=v_first,changed_at=pg_catalog.now() WHERE singleton;
    IF v_first='DESTINATION' THEN
        RETURN QUERY SELECT 'DESTINATION'::text,NULL::text,NULL::text,d.job_id,d.bucket_id,d.object_path,d.claim_token
          FROM public.claim_destination_media_cleanup_jobs(p_batch_size) AS d;
        GET DIAGNOSTICS v_count=ROW_COUNT;
        IF v_count<p_batch_size THEN
            RETURN QUERY SELECT 'REFERENCE'::text,r.owner_type,r.owner_code,r.job_id,r.bucket_id,r.object_path,r.claim_token
              FROM public.claim_reference_media_cleanup_jobs(p_batch_size-v_count) AS r;
        END IF;
    ELSE
        RETURN QUERY SELECT 'REFERENCE'::text,r.owner_type,r.owner_code,r.job_id,r.bucket_id,r.object_path,r.claim_token
          FROM public.claim_reference_media_cleanup_jobs(p_batch_size) AS r;
        GET DIAGNOSTICS v_count=ROW_COUNT;
        IF v_count<p_batch_size THEN
            RETURN QUERY SELECT 'DESTINATION'::text,NULL::text,NULL::text,d.job_id,d.bucket_id,d.object_path,d.claim_token
              FROM public.claim_destination_media_cleanup_jobs(p_batch_size-v_count) AS d;
        END IF;
    END IF;
END;
$function$;
ALTER FUNCTION public.claim_media_cleanup_jobs(integer) OWNER TO postgres;

-- Security boundary: all reference pointer writes now go through the RPCs;
-- active public/Admin read policies and existing audit triggers are preserved.
REVOKE UPDATE ON TABLE public.regions,public.categories FROM authenticated;
REVOKE UPDATE(image_storage_path) ON public.regions,public.categories FROM authenticated;

CREATE OR REPLACE FUNCTION bandoora_private.reference_upload_is_active(p_path text)
RETURNS boolean LANGUAGE sql VOLATILE SECURITY DEFINER SET search_path=''
AS $function$
    SELECT bandoora_private.reference_media_upload_is_active(p_path);
$function$;
ALTER FUNCTION bandoora_private.reference_upload_is_active(text) OWNER TO postgres;
REVOKE ALL ON FUNCTION bandoora_private.reference_upload_is_active(text) FROM PUBLIC,anon,service_role;
GRANT EXECUTE ON FUNCTION bandoora_private.reference_upload_is_active(text) TO authenticated;

DROP POLICY bandoora_reference_admin_insert ON storage.objects;
CREATE POLICY bandoora_reference_admin_insert ON storage.objects FOR INSERT TO authenticated WITH CHECK (
    objects.bucket_id='bandoora-reference-media'
    AND bandoora_private.reference_upload_is_active(objects.name)
);

DO $postflight$
BEGIN
    IF has_table_privilege('authenticated','public.regions','UPDATE')
       OR has_table_privilege('authenticated','public.categories','UPDATE')
       OR has_column_privilege('authenticated','public.regions','image_storage_path','UPDATE')
       OR has_column_privilege('authenticated','public.categories','image_storage_path','UPDATE') THEN
        RAISE EXCEPTION 'Direct reference image pointer UPDATE privilege remains';
    END IF;
    IF NOT EXISTS(SELECT 1 FROM pg_catalog.pg_policy p WHERE p.polrelid='storage.objects'::regclass
        AND p.polname='bandoora_reference_admin_insert' AND p.polcmd='a'
        AND p.polpermissive AND p.polqual IS NULL
        AND p.polroles=ARRAY[(SELECT oid FROM pg_catalog.pg_roles WHERE rolname='authenticated')::oid]
        AND pg_catalog.pg_get_expr(p.polwithcheck,p.polrelid) LIKE '%reference_upload_is_active%'
        AND pg_catalog.pg_get_expr(p.polwithcheck,p.polrelid) LIKE '%bandoora-reference-media%') THEN
        RAISE EXCEPTION 'Registered reference-upload Storage policy is missing';
    END IF;
    IF EXISTS(SELECT 1 FROM pg_catalog.pg_policy p WHERE p.polrelid='storage.objects'::regclass AND p.polcmd IN ('w','d','*')) THEN
        RAISE EXCEPTION 'Storage UPDATE/DELETE/ALL policy appeared during reference migration';
    END IF;
    IF NOT EXISTS(SELECT 1 FROM pg_catalog.pg_trigger t WHERE t.tgrelid='public.regions'::regclass
        AND t.tgname='regions_admin_media_audit' AND t.tgenabled<>'D')
       OR NOT EXISTS(SELECT 1 FROM pg_catalog.pg_trigger t WHERE t.tgrelid='public.categories'::regclass
        AND t.tgname='categories_admin_media_audit' AND t.tgenabled<>'D') THEN
        RAISE EXCEPTION 'Existing reference media audit triggers must remain enabled';
    END IF;
    IF NOT has_function_privilege('authenticated','bandoora_private.reference_upload_is_active(text)'::regprocedure,'EXECUTE')
       OR has_function_privilege('anon','bandoora_private.reference_upload_is_active(text)'::regprocedure,'EXECUTE')
       OR has_function_privilege('service_role','bandoora_private.reference_upload_is_active(text)'::regprocedure,'EXECUTE')
       OR EXISTS (SELECT 1 FROM pg_catalog.pg_proc p
          CROSS JOIN LATERAL pg_catalog.aclexplode(COALESCE(p.proacl,pg_catalog.acldefault('f',p.proowner))) acl
          WHERE p.oid='bandoora_private.reference_upload_is_active(text)'::regprocedure
            AND acl.grantee=0 AND acl.privilege_type='EXECUTE') THEN
        RAISE EXCEPTION 'Reference upload policy helper grants do not match the RLS contract';
    END IF;
END;
$postflight$;

REVOKE ALL ON FUNCTION bandoora_private.reference_media_path_valid(text,text,uuid,text) FROM PUBLIC,anon,authenticated,service_role;
REVOKE ALL ON FUNCTION bandoora_private.reference_media_lock_path(text) FROM PUBLIC,anon,authenticated,service_role;
REVOKE ALL ON FUNCTION bandoora_private.reference_media_lock_paths(text[]) FROM PUBLIC,anon,authenticated,service_role;
REVOKE ALL ON FUNCTION bandoora_private.reference_media_enqueue_cleanup(uuid,text,text,text) FROM PUBLIC,anon,authenticated,service_role;
REVOKE ALL ON FUNCTION bandoora_private.reference_media_upload_is_active(text) FROM PUBLIC,anon,authenticated,service_role;
REVOKE ALL ON FUNCTION bandoora_private.reference_media_require_registered_object() FROM PUBLIC,anon,authenticated,service_role;
REVOKE ALL ON FUNCTION bandoora_private.reference_upload_is_active(text) FROM PUBLIC,anon,authenticated,service_role;
GRANT USAGE ON SCHEMA bandoora_private TO authenticated;
GRANT EXECUTE ON FUNCTION bandoora_private.reference_upload_is_active(text) TO authenticated;

REVOKE ALL ON FUNCTION public.begin_reference_media_operation(uuid,text,text,text,text),
    public.finish_reference_media_operation(uuid),public.remove_reference_media(uuid,text,text,text),
    public.get_reference_media_operation(uuid),public.reference_media_cleanup_status(text,text),
    public.retry_reference_media_cleanup(uuid),public.claim_reference_media_cleanup_jobs(integer),
    public.complete_reference_media_cleanup(uuid,uuid),public.fail_reference_media_cleanup(uuid,uuid,text),
    public.claim_media_cleanup_jobs(integer) FROM PUBLIC,anon,authenticated,service_role;
GRANT EXECUTE ON FUNCTION public.begin_reference_media_operation(uuid,text,text,text,text),
    public.finish_reference_media_operation(uuid),public.remove_reference_media(uuid,text,text,text),
    public.get_reference_media_operation(uuid),public.reference_media_cleanup_status(text,text),
    public.retry_reference_media_cleanup(uuid) TO authenticated;
GRANT EXECUTE ON FUNCTION public.claim_reference_media_cleanup_jobs(integer),
    public.complete_reference_media_cleanup(uuid,uuid),public.fail_reference_media_cleanup(uuid,uuid,text),
    public.claim_media_cleanup_jobs(integer) TO service_role;

COMMIT;
