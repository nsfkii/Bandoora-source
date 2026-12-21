-- Bandoora Phase 2.7.4B.1, Stage A proposal.
-- PREPARED ONLY: do not execute remotely without targeted review and approval.
-- Run after 002, 00250 and 003. Worker claims stay disabled and legacy writes remain
-- available until Stage B clients are migrated and Stage C atomically closes them.

BEGIN;

CREATE TABLE bandoora_private.media_lifecycle_control (
    singleton boolean PRIMARY KEY DEFAULT true CHECK (singleton),
    worker_enabled boolean NOT NULL DEFAULT false,
    write_boundary_enforced boolean NOT NULL DEFAULT false,
    changed_at timestamptz NOT NULL DEFAULT pg_catalog.now()
);
INSERT INTO bandoora_private.media_lifecycle_control(singleton, worker_enabled, write_boundary_enforced)
VALUES (true, false, false);

CREATE TABLE bandoora_private.destination_image_operations (
    operation_id uuid PRIMARY KEY,
    actor_user_id uuid NOT NULL,
    destination_id uuid NOT NULL,
    action text NOT NULL CHECK (action IN ('ADD', 'REPLACE', 'REMOVE', 'DELETE_DESTINATION')),
    image_kind text,
    slot smallint,
    expected_metadata_id uuid,
    expected_object_path text,
    new_object_path text,
    expected_updated_at timestamptz,
    expected_name text,
    state text NOT NULL CHECK (state IN ('UPLOADING', 'COMMITTED', 'CONFLICTED', 'REJECTED', 'EXPIRED')),
    result_metadata_id uuid,
    cleanup_job_id uuid,
    created_at timestamptz NOT NULL DEFAULT pg_catalog.now(),
    updated_at timestamptz NOT NULL DEFAULT pg_catalog.now(),
    expires_at timestamptz NOT NULL,
    CONSTRAINT media_operation_slot_shape CHECK (
        (action = 'DELETE_DESTINATION' AND image_kind IS NULL AND slot IS NULL
            AND expected_metadata_id IS NULL AND expected_object_path IS NULL AND new_object_path IS NULL)
        OR
        (action <> 'DELETE_DESTINATION' AND image_kind IN ('MAIN', 'GALLERY')
            AND ((image_kind = 'MAIN' AND slot = 0) OR (image_kind = 'GALLERY' AND slot BETWEEN 1 AND 3)))
    ),
    CONSTRAINT media_operation_expected_shape CHECK (
        (action = 'ADD' AND expected_metadata_id IS NULL AND expected_object_path IS NULL AND new_object_path IS NOT NULL)
        OR (action = 'REPLACE' AND expected_metadata_id IS NOT NULL AND expected_object_path IS NOT NULL AND new_object_path IS NOT NULL)
        OR (action = 'REMOVE' AND expected_metadata_id IS NOT NULL AND expected_object_path IS NOT NULL AND new_object_path IS NULL)
        OR (action = 'DELETE_DESTINATION' AND expected_updated_at IS NOT NULL AND expected_name IS NOT NULL)
    )
);
CREATE UNIQUE INDEX destination_image_active_slot_operation_idx
    ON bandoora_private.destination_image_operations(destination_id, image_kind, slot)
    WHERE state = 'UPLOADING' AND action IN ('ADD', 'REPLACE');
CREATE UNIQUE INDEX destination_image_active_path_operation_idx
    ON bandoora_private.destination_image_operations(new_object_path)
    WHERE new_object_path IS NOT NULL AND state = 'UPLOADING';

CREATE TABLE bandoora_private.destination_media_cleanup_jobs (
    job_id uuid PRIMARY KEY DEFAULT pg_catalog.gen_random_uuid(),
    operation_id uuid NOT NULL REFERENCES bandoora_private.destination_image_operations(operation_id) ON DELETE RESTRICT,
    destination_id uuid NOT NULL,
    bucket_id text NOT NULL CHECK (bucket_id = 'bandoora-destination-images'),
    object_path text NOT NULL,
    state text NOT NULL DEFAULT 'PENDING' CHECK (state IN ('PENDING', 'PROCESSING', 'RETRY', 'COMPLETE', 'FAILED_REVIEW', 'BLOCKED_REFERENCE')),
    attempts smallint NOT NULL DEFAULT 0 CHECK (attempts BETWEEN 0 AND 8),
    retry_generation integer NOT NULL DEFAULT 0 CHECK (retry_generation >= 0),
    next_attempt_at timestamptz NOT NULL DEFAULT pg_catalog.now(),
    claim_token uuid,
    lease_until timestamptz,
    last_error_code text CHECK (last_error_code IS NULL OR last_error_code ~ '^[A-Za-z][A-Za-z0-9_]{0,63}$'),
    created_at timestamptz NOT NULL DEFAULT pg_catalog.now(),
    completed_at timestamptz,
    UNIQUE (bucket_id, object_path),
    CHECK (object_path ~ '^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}/[a-z0-9][a-z0-9_-]{0,60}-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}[.]jpg$'),
    CHECK ((state = 'PROCESSING') = (claim_token IS NOT NULL AND lease_until IS NOT NULL)),
    CHECK ((state = 'COMPLETE') = (completed_at IS NOT NULL))
);
CREATE INDEX destination_media_cleanup_due_idx
    ON bandoora_private.destination_media_cleanup_jobs(next_attempt_at, created_at)
    WHERE state IN ('PENDING', 'RETRY', 'PROCESSING');
CREATE INDEX destination_media_cleanup_destination_idx
    ON bandoora_private.destination_media_cleanup_jobs(destination_id, state);

CREATE TABLE bandoora_private.destination_media_tombstones (
    bucket_id text NOT NULL CHECK (bucket_id = 'bandoora-destination-images'),
    object_path text NOT NULL,
    job_id uuid NOT NULL UNIQUE REFERENCES bandoora_private.destination_media_cleanup_jobs(job_id) ON DELETE RESTRICT,
    tombstoned_at timestamptz NOT NULL DEFAULT pg_catalog.now(),
    PRIMARY KEY (bucket_id, object_path),
    CHECK (object_path ~ '^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}/[a-z0-9][a-z0-9_-]{0,60}-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}[.]jpg$')
);

-- Transaction-local capability marker used only by the trusted replacement RPC.
-- It closes the Stage A direct-DELETE gap for published MAIN media while legacy
-- metadata DELETE remains granted. API roles have no access to this table.
CREATE TABLE bandoora_private.destination_media_write_context (
    transaction_id bigint NOT NULL,
    actor_user_id uuid NOT NULL,
    operation_id uuid NOT NULL,
    destination_id uuid NOT NULL,
    metadata_id uuid NOT NULL,
    object_path text NOT NULL,
    action text NOT NULL CHECK (action = 'REPLACE'),
    PRIMARY KEY (transaction_id, metadata_id)
);

REVOKE ALL ON TABLE bandoora_private.media_lifecycle_control,
    bandoora_private.destination_image_operations,
    bandoora_private.destination_media_cleanup_jobs,
    bandoora_private.destination_media_tombstones,
    bandoora_private.destination_media_write_context
FROM PUBLIC, anon, authenticated, service_role;

CREATE OR REPLACE FUNCTION bandoora_private.media_assert_admin()
RETURNS uuid
LANGUAGE plpgsql SECURITY DEFINER SET search_path = ''
AS $function$
DECLARE v_actor uuid := auth.uid();
BEGIN
    IF v_actor IS NULL OR NOT EXISTS (
        SELECT 1 FROM public.user_roles AS ur WHERE ur.user_id = v_actor AND ur.role = 'ADMIN'
    ) THEN
        RAISE EXCEPTION 'Admin authorization required' USING ERRCODE = '42501';
    END IF;
    RETURN v_actor;
END;
$function$;
ALTER FUNCTION bandoora_private.media_assert_admin() OWNER TO postgres;

CREATE OR REPLACE FUNCTION bandoora_private.media_lock_path(p_path text)
RETURNS void
LANGUAGE sql VOLATILE SECURITY DEFINER SET search_path = ''
AS $function$
    SELECT pg_catalog.pg_advisory_xact_lock(
        pg_catalog.hashtextextended('bandoora-destination-images|' || p_path, 0)
    );
$function$;
ALTER FUNCTION bandoora_private.media_lock_path(text) OWNER TO postgres;

CREATE OR REPLACE FUNCTION bandoora_private.media_lock_paths(p_paths text[])
RETURNS void LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = ''
AS $function$
DECLARE v_path text;
BEGIN
    FOR v_path IN SELECT DISTINCT x FROM pg_catalog.unnest(p_paths) AS u(x)
        WHERE x IS NOT NULL ORDER BY x
    LOOP
        PERFORM bandoora_private.media_lock_path(v_path);
    END LOOP;
END;
$function$;
ALTER FUNCTION bandoora_private.media_lock_paths(text[]) OWNER TO postgres;

CREATE OR REPLACE FUNCTION bandoora_private.media_path_valid(p_destination uuid, p_operation uuid, p_path text)
RETURNS boolean
LANGUAGE sql IMMUTABLE SET search_path = ''
AS $function$
    SELECT p_path IS NOT NULL AND p_path ~ (
        '^' || p_destination::text || '/[a-z0-9][a-z0-9_-]{0,60}-' || p_operation::text || '[.]jpg$'
    );
$function$;
ALTER FUNCTION bandoora_private.media_path_valid(uuid, uuid, text) OWNER TO postgres;

CREATE OR REPLACE FUNCTION bandoora_private.media_enqueue_cleanup(
    p_operation uuid, p_destination uuid, p_path text
)
RETURNS uuid
LANGUAGE plpgsql SECURITY DEFINER SET search_path = ''
AS $function$
DECLARE v_job uuid;
BEGIN
    IF p_operation IS NULL OR p_destination IS NULL OR p_path IS NULL THEN
        RAISE EXCEPTION 'Cleanup identity is required' USING ERRCODE = '22023';
    END IF;
    PERFORM bandoora_private.media_lock_path(p_path);
    IF EXISTS (SELECT 1 FROM public.destination_images AS di WHERE di.storage_object_path = p_path) THEN
        RAISE EXCEPTION 'Referenced object cannot be queued for cleanup' USING ERRCODE = '23514';
    END IF;
    SELECT j.job_id INTO v_job FROM bandoora_private.destination_media_cleanup_jobs AS j
    WHERE j.bucket_id = 'bandoora-destination-images' AND j.object_path = p_path FOR UPDATE;
    IF v_job IS NOT NULL THEN RETURN v_job; END IF;
    INSERT INTO bandoora_private.destination_media_cleanup_jobs(operation_id, destination_id, bucket_id, object_path)
    VALUES (p_operation, p_destination, 'bandoora-destination-images', p_path)
    RETURNING job_id INTO v_job;
    INSERT INTO bandoora_private.destination_media_tombstones(bucket_id, object_path, job_id)
    VALUES ('bandoora-destination-images', p_path, v_job);
    RETURN v_job;
END;
$function$;
ALTER FUNCTION bandoora_private.media_enqueue_cleanup(uuid, uuid, text) OWNER TO postgres;

CREATE OR REPLACE FUNCTION bandoora_private.destination_image_tombstone_guard()
RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = ''
AS $function$
BEGIN
    PERFORM bandoora_private.media_lock_path(NEW.storage_object_path);
    IF EXISTS (
        SELECT 1 FROM bandoora_private.destination_media_tombstones AS t
        WHERE t.bucket_id = 'bandoora-destination-images' AND t.object_path = NEW.storage_object_path
    ) THEN
        RAISE EXCEPTION 'Tombstoned media path cannot be referenced again' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END;
$function$;
ALTER FUNCTION bandoora_private.destination_image_tombstone_guard() OWNER TO postgres;
CREATE TRIGGER destination_images_tombstone_guard
    BEFORE INSERT ON public.destination_images
    FOR EACH ROW EXECUTE FUNCTION bandoora_private.destination_image_tombstone_guard();

CREATE OR REPLACE FUNCTION bandoora_private.destination_image_published_main_delete_guard()
RETURNS trigger LANGUAGE plpgsql SECURITY DEFINER SET search_path = ''
AS $function$
DECLARE v_publication_status text;
BEGIN
    IF OLD.image_kind = 'MAIN' AND OLD.slot = 0 THEN
       -- The metadata DELETE already owns the image tuple. Never wait for the
       -- parent here: publication owns destination -> image, so NOWAIT breaks
       -- the only possible inversion without allowing a published MAIN loss.
       SELECT d.publication_status INTO v_publication_status
       FROM public.destinations AS d WHERE d.id = OLD.destination_id FOR UPDATE NOWAIT;
    END IF;
    IF OLD.image_kind = 'MAIN' AND OLD.slot = 0
       AND v_publication_status = 'PUBLISHED'
       AND NOT EXISTS (
           SELECT 1 FROM bandoora_private.destination_media_write_context c
           JOIN bandoora_private.destination_image_operations op ON op.operation_id = c.operation_id
           JOIN storage.objects o ON o.bucket_id = 'bandoora-destination-images' AND o.name = op.new_object_path
           WHERE c.transaction_id = pg_catalog.txid_current()
             AND c.actor_user_id = auth.uid() AND c.destination_id = OLD.destination_id
             AND c.metadata_id = OLD.id AND c.object_path = OLD.storage_object_path
             AND c.action = 'REPLACE' AND op.actor_user_id = auth.uid()
             AND op.state = 'UPLOADING' AND op.action = 'REPLACE'
             AND op.expected_metadata_id = OLD.id AND op.expected_object_path = OLD.storage_object_path
             AND pg_catalog.lower(o.metadata ->> 'mimetype') = 'image/jpeg'
             AND (o.metadata ->> 'size') ~ '^[0-9]+$'
             AND (o.metadata ->> 'size')::bigint BETWEEN 1 AND 4194304
       ) THEN
        RAISE EXCEPTION 'Published main photo must be atomically replaced, not removed' USING ERRCODE = '23514';
    END IF;
    RETURN OLD;
END;
$function$;
ALTER FUNCTION bandoora_private.destination_image_published_main_delete_guard() OWNER TO postgres;
CREATE TRIGGER destination_images_published_main_delete_guard
    BEFORE DELETE ON public.destination_images
    FOR EACH ROW EXECUTE FUNCTION bandoora_private.destination_image_published_main_delete_guard();

CREATE OR REPLACE FUNCTION bandoora_private.destination_upload_is_active(p_object_path text)
RETURNS boolean
LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = ''
AS $function$
DECLARE v_actor uuid := auth.uid();
BEGIN
    IF v_actor IS NULL OR p_object_path IS NULL THEN RETURN false; END IF;
    PERFORM bandoora_private.media_lock_path(p_object_path);
    RETURN EXISTS (
        SELECT 1 FROM bandoora_private.destination_image_operations AS op
        WHERE op.actor_user_id = v_actor AND op.action IN ('ADD', 'REPLACE')
          AND op.state = 'UPLOADING' AND op.expires_at > pg_catalog.clock_timestamp()
          AND op.new_object_path = p_object_path
    ) AND NOT EXISTS (
        SELECT 1 FROM bandoora_private.destination_media_tombstones AS t
        WHERE t.bucket_id = 'bandoora-destination-images' AND t.object_path = p_object_path
    );
END;
$function$;
ALTER FUNCTION bandoora_private.destination_upload_is_active(text) OWNER TO postgres;

CREATE OR REPLACE FUNCTION public.begin_destination_image_operation(
    p_operation_id uuid,
    p_destination_id uuid,
    p_action text,
    p_image_kind text,
    p_slot smallint,
    p_expected_metadata_id uuid,
    p_expected_object_path text,
    p_new_object_path text
)
RETURNS jsonb
LANGUAGE plpgsql SECURITY DEFINER SET search_path = ''
AS $function$
DECLARE
    v_actor uuid := bandoora_private.media_assert_admin();
    v_status text;
    v_existing_id uuid;
    v_existing_path text;
    v_op bandoora_private.destination_image_operations%ROWTYPE;
    v_cleanup uuid;
BEGIN
    IF p_operation_id IS NULL OR p_destination_id IS NULL OR p_action IS NULL
       OR p_image_kind IS NULL OR p_slot IS NULL OR p_new_object_path IS NULL
       OR p_action NOT IN ('ADD', 'REPLACE')
       OR NOT ((p_image_kind = 'MAIN' AND p_slot = 0) OR (p_image_kind = 'GALLERY' AND p_slot BETWEEN 1 AND 3))
       OR NOT bandoora_private.media_path_valid(p_destination_id, p_operation_id, p_new_object_path) THEN
        RAISE EXCEPTION 'Invalid media operation input' USING ERRCODE = '22023';
    END IF;
    IF (p_action = 'ADD' AND (p_expected_metadata_id IS NOT NULL OR p_expected_object_path IS NOT NULL))
       OR (p_action = 'REPLACE' AND (p_expected_metadata_id IS NULL OR p_expected_object_path IS NULL
           OR p_expected_object_path !~ ('^' || p_destination_id::text || '/[a-z0-9][a-z0-9_-]{0,60}-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}[.]jpg$'))) THEN
        RAISE EXCEPTION 'Invalid expected media identity' USING ERRCODE = '22023';
    END IF;
    PERFORM 1 FROM public.destinations AS d WHERE d.id = p_destination_id FOR UPDATE;
    IF NOT FOUND THEN RAISE EXCEPTION 'Destination unavailable' USING ERRCODE = 'P0002'; END IF;
    SELECT d.publication_status INTO v_status FROM public.destinations AS d WHERE d.id = p_destination_id;
    SELECT * INTO v_op FROM bandoora_private.destination_image_operations AS op
    WHERE op.operation_id = p_operation_id FOR UPDATE;
    IF FOUND THEN
        IF v_op.actor_user_id IS DISTINCT FROM v_actor OR v_op.destination_id IS DISTINCT FROM p_destination_id
           OR v_op.action IS DISTINCT FROM p_action OR v_op.image_kind IS DISTINCT FROM p_image_kind
           OR v_op.slot IS DISTINCT FROM p_slot
           OR v_op.expected_metadata_id IS DISTINCT FROM p_expected_metadata_id
           OR v_op.expected_object_path IS DISTINCT FROM p_expected_object_path
           OR v_op.new_object_path IS DISTINCT FROM p_new_object_path THEN
            RAISE EXCEPTION 'Operation identity conflict' USING ERRCODE = '23505';
        END IF;
        RETURN pg_catalog.jsonb_build_object('operation_id', p_operation_id, 'state', v_op.state,
            'cleanup_job_id', v_op.cleanup_job_id, 'expires_at', v_op.expires_at);
    END IF;
    -- Retire expired reservations for this slot before the partial unique index is
    -- consulted by INSERT. The exact registered path is tombstoned for cleanup.
    FOR v_op IN SELECT op.* FROM bandoora_private.destination_image_operations AS op
        WHERE op.destination_id = p_destination_id AND op.image_kind = p_image_kind AND op.slot = p_slot
          AND op.action IN ('ADD', 'REPLACE') AND op.state = 'UPLOADING'
          AND op.expires_at <= pg_catalog.clock_timestamp()
        ORDER BY op.operation_id
        FOR UPDATE
    LOOP
        PERFORM bandoora_private.media_lock_paths(ARRAY[v_op.new_object_path]);
        IF EXISTS (SELECT 1 FROM public.destination_images AS di WHERE di.storage_object_path = v_op.new_object_path) THEN
            UPDATE bandoora_private.destination_image_operations
            SET state = 'CONFLICTED', updated_at = pg_catalog.now()
            WHERE operation_id = v_op.operation_id;
        ELSE
            v_cleanup := bandoora_private.media_enqueue_cleanup(v_op.operation_id, p_destination_id, v_op.new_object_path);
            UPDATE bandoora_private.destination_image_operations SET state = 'EXPIRED', cleanup_job_id=v_cleanup,
                updated_at = pg_catalog.now()
            WHERE operation_id = v_op.operation_id;
        END IF;
    END LOOP;
    SELECT di.id, di.storage_object_path INTO v_existing_id, v_existing_path
    FROM public.destination_images AS di WHERE di.destination_id = p_destination_id
      AND di.image_kind = p_image_kind AND di.slot = p_slot;
    IF p_action = 'ADD' AND v_existing_id IS NOT NULL THEN
        RETURN pg_catalog.jsonb_build_object('state', 'CONFLICT');
    ELSIF p_action = 'REPLACE' AND (v_existing_id IS DISTINCT FROM p_expected_metadata_id OR v_existing_path IS DISTINCT FROM p_expected_object_path) THEN
        RETURN pg_catalog.jsonb_build_object('state', 'CONFLICT');
    END IF;
    PERFORM bandoora_private.media_lock_paths(ARRAY[p_expected_object_path, p_new_object_path]);
    SELECT di.id, di.storage_object_path INTO v_existing_id, v_existing_path
    FROM public.destination_images AS di WHERE di.destination_id = p_destination_id
      AND di.image_kind = p_image_kind AND di.slot = p_slot FOR UPDATE;
    IF p_action = 'ADD' AND v_existing_id IS NOT NULL
       OR p_action = 'REPLACE' AND (v_existing_id IS DISTINCT FROM p_expected_metadata_id OR v_existing_path IS DISTINCT FROM p_expected_object_path) THEN
        RETURN pg_catalog.jsonb_build_object('state', 'CONFLICT');
    END IF;
    IF EXISTS (SELECT 1 FROM bandoora_private.destination_image_operations op
        WHERE op.destination_id=p_destination_id AND op.image_kind=p_image_kind AND op.slot=p_slot
          AND op.action IN ('ADD','REPLACE') AND op.state='UPLOADING'
          AND op.expires_at > pg_catalog.clock_timestamp()) THEN
        RETURN pg_catalog.jsonb_build_object('state','CONFLICT');
    END IF;
    IF EXISTS (SELECT 1 FROM bandoora_private.destination_media_tombstones AS t
        WHERE t.bucket_id = 'bandoora-destination-images' AND t.object_path = p_new_object_path) THEN
        RAISE EXCEPTION 'Object path is tombstoned' USING ERRCODE = '23514';
    END IF;
    IF EXISTS (SELECT 1 FROM storage.objects AS o
        WHERE o.bucket_id = 'bandoora-destination-images' AND o.name = p_new_object_path) THEN
        RAISE EXCEPTION 'Versioned object path already exists' USING ERRCODE = '23505';
    END IF;
    INSERT INTO bandoora_private.destination_image_operations(
        operation_id, actor_user_id, destination_id, action, image_kind, slot,
        expected_metadata_id, expected_object_path, new_object_path, state, expires_at
    ) VALUES (
        p_operation_id, v_actor, p_destination_id, p_action, p_image_kind, p_slot,
        p_expected_metadata_id, p_expected_object_path, p_new_object_path, 'UPLOADING',
        pg_catalog.clock_timestamp() + interval '24 hours'
    );
    RETURN pg_catalog.jsonb_build_object('operation_id', p_operation_id, 'state', 'UPLOADING',
        'expires_at', (SELECT op.expires_at FROM bandoora_private.destination_image_operations op WHERE op.operation_id=p_operation_id));
END;
$function$;
ALTER FUNCTION public.begin_destination_image_operation(uuid, uuid, text, text, smallint, uuid, text, text) OWNER TO postgres;

CREATE OR REPLACE FUNCTION public.finish_destination_image_operation(p_operation_id uuid)
RETURNS jsonb
LANGUAGE plpgsql SECURITY DEFINER SET search_path = ''
AS $function$
DECLARE
    v_actor uuid := bandoora_private.media_assert_admin();
    v_probe bandoora_private.destination_image_operations%ROWTYPE;
    v_op bandoora_private.destination_image_operations%ROWTYPE;
    v_current_id uuid;
    v_current_path text;
    v_new_id uuid;
    v_cleanup uuid;
BEGIN
    IF p_operation_id IS NULL THEN RAISE EXCEPTION 'Operation id is required' USING ERRCODE = '22023'; END IF;
    SELECT * INTO v_probe FROM bandoora_private.destination_image_operations AS op
    WHERE op.operation_id = p_operation_id;
    IF NOT FOUND OR v_probe.actor_user_id <> v_actor THEN RAISE EXCEPTION 'Operation unavailable' USING ERRCODE = '42501'; END IF;
    IF v_probe.state <> 'UPLOADING' THEN
        RETURN pg_catalog.jsonb_build_object('state', v_probe.state, 'metadata_id', v_probe.result_metadata_id,
            'cleanup_job_id', v_probe.cleanup_job_id);
    END IF;
    PERFORM 1 FROM public.destinations d WHERE d.id=v_probe.destination_id FOR UPDATE;
    -- A missing destination is an expected conflict; otherwise lock order is
    -- destination -> operation -> sorted object paths -> metadata rows -> jobs.
    SELECT * INTO v_op FROM bandoora_private.destination_image_operations op
    WHERE op.operation_id=p_operation_id FOR UPDATE;
    IF NOT FOUND OR v_op.actor_user_id <> v_actor THEN RAISE EXCEPTION 'Operation unavailable' USING ERRCODE = '42501'; END IF;
    IF v_op.state <> 'UPLOADING' OR v_op.action NOT IN ('ADD', 'REPLACE') THEN
        RETURN pg_catalog.jsonb_build_object('state', v_op.state, 'metadata_id', v_op.result_metadata_id,
            'cleanup_job_id', v_op.cleanup_job_id);
    END IF;
    PERFORM bandoora_private.media_lock_paths(ARRAY[v_op.expected_object_path, v_op.new_object_path]);
    IF v_op.expires_at <= pg_catalog.clock_timestamp() THEN
        IF EXISTS (SELECT 1 FROM public.destination_images AS di WHERE di.storage_object_path = v_op.new_object_path) THEN
            UPDATE bandoora_private.destination_image_operations SET state = 'CONFLICTED', updated_at=pg_catalog.now()
            WHERE operation_id = p_operation_id;
            RETURN pg_catalog.jsonb_build_object('state', 'CONFLICTED', 'cleanup_job_id', v_op.cleanup_job_id);
        END IF;
        v_cleanup := bandoora_private.media_enqueue_cleanup(p_operation_id, v_op.destination_id, v_op.new_object_path);
        UPDATE bandoora_private.destination_image_operations SET state='EXPIRED', cleanup_job_id = v_cleanup, updated_at=pg_catalog.now()
        WHERE operation_id = p_operation_id;
        RETURN pg_catalog.jsonb_build_object('state', 'EXPIRED', 'cleanup_job_id', v_cleanup);
    END IF;
    IF NOT EXISTS (SELECT 1 FROM public.destinations d WHERE d.id=v_op.destination_id) THEN
        UPDATE bandoora_private.destination_image_operations SET state = 'CONFLICTED', updated_at = pg_catalog.now() WHERE operation_id = p_operation_id;
        v_cleanup := bandoora_private.media_enqueue_cleanup(p_operation_id, v_op.destination_id, v_op.new_object_path);
        UPDATE bandoora_private.destination_image_operations SET cleanup_job_id=v_cleanup WHERE operation_id=p_operation_id;
        RETURN pg_catalog.jsonb_build_object('state', 'CONFLICTED', 'cleanup_job_id', v_cleanup);
    END IF;
    IF EXISTS (SELECT 1 FROM bandoora_private.destination_media_tombstones AS t
        WHERE t.bucket_id = 'bandoora-destination-images' AND t.object_path = v_op.new_object_path) THEN
        UPDATE bandoora_private.destination_image_operations SET state='CONFLICTED', updated_at=pg_catalog.now()
        WHERE operation_id=p_operation_id;
        RETURN pg_catalog.jsonb_build_object('state', 'CONFLICTED', 'cleanup_job_id', v_op.cleanup_job_id);
    END IF;
    IF NOT EXISTS (
        SELECT 1 FROM storage.objects AS o
        WHERE o.bucket_id = 'bandoora-destination-images' AND o.name = v_op.new_object_path
          AND pg_catalog.lower(o.metadata ->> 'mimetype') = 'image/jpeg'
          AND (o.metadata ->> 'size') ~ '^[0-9]+$'
          AND (o.metadata ->> 'size')::bigint BETWEEN 1 AND 4194304
    ) THEN
        RETURN pg_catalog.jsonb_build_object('state', 'OBJECT_NOT_CONFIRMED');
    END IF;
    SELECT di.id, di.storage_object_path INTO v_current_id, v_current_path
    FROM public.destination_images AS di
    WHERE di.destination_id = v_op.destination_id AND di.image_kind = v_op.image_kind AND di.slot = v_op.slot FOR UPDATE;
    IF v_op.action = 'ADD' AND v_current_id IS NOT NULL
       OR v_op.action = 'REPLACE' AND (v_current_id IS DISTINCT FROM v_op.expected_metadata_id OR v_current_path IS DISTINCT FROM v_op.expected_object_path) THEN
        UPDATE bandoora_private.destination_image_operations SET state = 'CONFLICTED', updated_at = pg_catalog.now() WHERE operation_id = p_operation_id;
        v_cleanup := bandoora_private.media_enqueue_cleanup(p_operation_id, v_op.destination_id, v_op.new_object_path);
        UPDATE bandoora_private.destination_image_operations SET cleanup_job_id = v_cleanup WHERE operation_id = p_operation_id;
        RETURN pg_catalog.jsonb_build_object('state', 'CONFLICTED', 'cleanup_job_id', v_cleanup);
    END IF;
    IF v_op.action = 'REPLACE' THEN
        IF v_op.image_kind='MAIN' AND v_op.slot=0 THEN
            INSERT INTO bandoora_private.destination_media_write_context(
                transaction_id, actor_user_id, operation_id, destination_id, metadata_id, object_path, action)
            VALUES (pg_catalog.txid_current(),v_actor,p_operation_id,v_op.destination_id,v_current_id,v_current_path,'REPLACE');
        END IF;
        DELETE FROM public.destination_images WHERE id = v_current_id;
        v_cleanup := bandoora_private.media_enqueue_cleanup(p_operation_id, v_op.destination_id, v_current_path);
        DELETE FROM bandoora_private.destination_media_write_context
        WHERE transaction_id=pg_catalog.txid_current() AND metadata_id=v_current_id;
    END IF;
    INSERT INTO public.destination_images(destination_id, storage_object_path, image_kind, slot)
    VALUES (v_op.destination_id, v_op.new_object_path, v_op.image_kind, v_op.slot)
    RETURNING id INTO v_new_id;
    UPDATE bandoora_private.destination_image_operations
    SET state = 'COMMITTED', result_metadata_id = v_new_id, cleanup_job_id = v_cleanup, updated_at = pg_catalog.now()
    WHERE operation_id = p_operation_id;
    RETURN pg_catalog.jsonb_build_object('state', 'COMMITTED', 'metadata_id', v_new_id, 'cleanup_job_id', v_cleanup);
END;
$function$;
ALTER FUNCTION public.finish_destination_image_operation(uuid) OWNER TO postgres;

CREATE OR REPLACE FUNCTION public.remove_destination_image(
    p_operation_id uuid, p_destination_id uuid, p_image_kind text, p_slot smallint,
    p_expected_metadata_id uuid, p_expected_object_path text
)
RETURNS jsonb
LANGUAGE plpgsql SECURITY DEFINER SET search_path = ''
AS $function$
DECLARE
    v_actor uuid := bandoora_private.media_assert_admin();
    v_probe bandoora_private.destination_image_operations%ROWTYPE;
    v_op bandoora_private.destination_image_operations%ROWTYPE;
    v_status text;
    v_job uuid;
BEGIN
    IF p_operation_id IS NULL OR p_destination_id IS NULL OR p_image_kind IS NULL OR p_slot IS NULL
       OR p_expected_metadata_id IS NULL OR p_expected_object_path IS NULL
       OR NOT ((p_image_kind = 'MAIN' AND p_slot = 0) OR (p_image_kind = 'GALLERY' AND p_slot BETWEEN 1 AND 3))
       OR p_expected_object_path !~ ('^' || p_destination_id::text || '/[a-z0-9][a-z0-9_-]{0,60}-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}[.]jpg$') THEN
        RAISE EXCEPTION 'Invalid remove request' USING ERRCODE = '22023';
    END IF;
    SELECT * INTO v_probe FROM bandoora_private.destination_image_operations AS op WHERE op.operation_id = p_operation_id;
    IF FOUND AND v_probe.state <> 'UPLOADING' THEN
        SELECT * INTO v_op FROM bandoora_private.destination_image_operations op WHERE op.operation_id=p_operation_id FOR UPDATE;
        IF v_op.actor_user_id IS DISTINCT FROM v_actor OR v_op.action IS DISTINCT FROM 'REMOVE'
            OR v_op.destination_id IS DISTINCT FROM p_destination_id
            OR v_op.image_kind IS DISTINCT FROM p_image_kind OR v_op.slot IS DISTINCT FROM p_slot
            OR v_op.expected_metadata_id IS DISTINCT FROM p_expected_metadata_id
            OR v_op.expected_object_path IS DISTINCT FROM p_expected_object_path THEN
            RAISE EXCEPTION 'Operation identity conflict' USING ERRCODE = '23505';
        END IF;
        IF v_op.state = 'COMMITTED' THEN RETURN pg_catalog.jsonb_build_object('state', 'COMMITTED', 'cleanup_job_id', v_op.cleanup_job_id); END IF;
        RETURN pg_catalog.jsonb_build_object('state', v_op.state);
    END IF;
    PERFORM 1 FROM public.destinations AS d WHERE d.id = p_destination_id FOR UPDATE;
    SELECT * INTO v_op FROM bandoora_private.destination_image_operations AS op WHERE op.operation_id = p_operation_id FOR UPDATE;
    IF FOUND THEN
        IF v_op.actor_user_id <> v_actor OR v_op.action <> 'REMOVE' OR v_op.destination_id <> p_destination_id
            OR v_op.image_kind IS DISTINCT FROM p_image_kind OR v_op.slot IS DISTINCT FROM p_slot
            OR v_op.expected_metadata_id IS DISTINCT FROM p_expected_metadata_id
            OR v_op.expected_object_path IS DISTINCT FROM p_expected_object_path THEN
            RAISE EXCEPTION 'Operation identity conflict' USING ERRCODE = '23505';
        END IF;
        RETURN pg_catalog.jsonb_build_object('state', v_op.state, 'cleanup_job_id', v_op.cleanup_job_id);
    END IF;
    SELECT d.publication_status INTO v_status FROM public.destinations AS d WHERE d.id = p_destination_id;
    IF NOT FOUND THEN RETURN pg_catalog.jsonb_build_object('state', 'MISSING'); END IF;
    IF p_image_kind = 'MAIN' AND v_status = 'PUBLISHED' THEN RETURN pg_catalog.jsonb_build_object('state', 'PUBLISHED_MAIN_PROTECTED'); END IF;
    PERFORM bandoora_private.media_lock_paths(ARRAY[p_expected_object_path]);
    PERFORM 1 FROM public.destination_images AS di WHERE di.id = p_expected_metadata_id
        AND di.destination_id = p_destination_id AND di.image_kind = p_image_kind AND di.slot = p_slot
        AND di.storage_object_path = p_expected_object_path FOR UPDATE;
    IF NOT FOUND THEN RETURN pg_catalog.jsonb_build_object('state', 'CONFLICT'); END IF;
    INSERT INTO bandoora_private.destination_image_operations(
        operation_id, actor_user_id, destination_id, action, image_kind, slot,
        expected_metadata_id, expected_object_path, state, expires_at
    ) VALUES (p_operation_id, v_actor, p_destination_id, 'REMOVE', p_image_kind, p_slot,
        p_expected_metadata_id, p_expected_object_path, 'COMMITTED', pg_catalog.clock_timestamp());
    DELETE FROM public.destination_images WHERE id = p_expected_metadata_id;
    v_job := bandoora_private.media_enqueue_cleanup(p_operation_id, p_destination_id, p_expected_object_path);
    UPDATE bandoora_private.destination_image_operations SET cleanup_job_id = v_job WHERE operation_id = p_operation_id;
    RETURN pg_catalog.jsonb_build_object('state', 'COMMITTED', 'cleanup_job_id', v_job);
END;
$function$;
ALTER FUNCTION public.remove_destination_image(uuid, uuid, text, smallint, uuid, text) OWNER TO postgres;

CREATE OR REPLACE FUNCTION public.delete_archived_destination_with_media(
    p_operation_id uuid, p_destination_id uuid, p_expected_updated_at timestamptz, p_expected_name text
)
RETURNS jsonb
LANGUAGE plpgsql SECURITY DEFINER SET search_path = ''
AS $function$
DECLARE
    v_actor uuid := bandoora_private.media_assert_admin();
    v_probe bandoora_private.destination_image_operations%ROWTYPE;
    v_op bandoora_private.destination_image_operations%ROWTYPE;
    v_status text;
    v_name text;
    v_updated timestamptz;
    v_photo record;
    v_paths text[];
    v_count integer := 0;
    v_job uuid;
BEGIN
    IF p_operation_id IS NULL OR p_destination_id IS NULL OR p_expected_updated_at IS NULL OR p_expected_name IS NULL THEN
        RAISE EXCEPTION 'Required destination deletion identity is missing' USING ERRCODE = '22023';
    END IF;
    SELECT * INTO v_probe FROM bandoora_private.destination_image_operations AS op WHERE op.operation_id = p_operation_id;
    IF FOUND AND v_probe.state <> 'UPLOADING' THEN
        SELECT * INTO v_op FROM bandoora_private.destination_image_operations op WHERE op.operation_id=p_operation_id FOR UPDATE;
        IF v_op.actor_user_id IS DISTINCT FROM v_actor OR v_op.destination_id IS DISTINCT FROM p_destination_id
           OR v_op.action IS DISTINCT FROM 'DELETE_DESTINATION'
           OR v_op.expected_updated_at IS DISTINCT FROM p_expected_updated_at OR v_op.expected_name IS DISTINCT FROM p_expected_name THEN
            RAISE EXCEPTION 'Operation identity conflict' USING ERRCODE = '23505';
        END IF;
        IF v_op.state = 'COMMITTED' THEN RETURN pg_catalog.jsonb_build_object('state', 'COMMITTED'); END IF;
        RETURN pg_catalog.jsonb_build_object('state', v_op.state);
    END IF;
    SELECT d.publication_status, d.name, d.updated_at INTO v_status, v_name, v_updated
    FROM public.destinations AS d WHERE d.id = p_destination_id FOR UPDATE;
    IF NOT FOUND THEN RETURN pg_catalog.jsonb_build_object('state', 'MISSING'); END IF;
    SELECT * INTO v_op FROM bandoora_private.destination_image_operations op WHERE op.operation_id=p_operation_id FOR UPDATE;
    IF FOUND THEN
        IF v_op.actor_user_id IS DISTINCT FROM v_actor OR v_op.destination_id IS DISTINCT FROM p_destination_id
           OR v_op.action IS DISTINCT FROM 'DELETE_DESTINATION'
           OR v_op.expected_updated_at IS DISTINCT FROM p_expected_updated_at OR v_op.expected_name IS DISTINCT FROM p_expected_name THEN
            RAISE EXCEPTION 'Operation identity conflict' USING ERRCODE = '23505';
        END IF;
        RETURN pg_catalog.jsonb_build_object('state',v_op.state,'cleanup_job_id',v_op.cleanup_job_id);
    END IF;
    IF v_status <> 'ARCHIVED' THEN RETURN pg_catalog.jsonb_build_object('state', 'NOT_ARCHIVED'); END IF;
    IF v_name IS DISTINCT FROM p_expected_name OR v_updated IS DISTINCT FROM p_expected_updated_at THEN
        RETURN pg_catalog.jsonb_build_object('state', 'CONFLICT');
    END IF;
    IF EXISTS (SELECT 1 FROM bandoora_private.destination_image_operations AS op
        WHERE op.destination_id = p_destination_id AND op.state = 'UPLOADING' AND op.expires_at > pg_catalog.clock_timestamp()) THEN
        RETURN pg_catalog.jsonb_build_object('state', 'MEDIA_OPERATION_ACTIVE');
    END IF;
    INSERT INTO bandoora_private.destination_image_operations(
        operation_id, actor_user_id, destination_id, action, expected_updated_at, expected_name, state, expires_at
    ) VALUES (p_operation_id, v_actor, p_destination_id, 'DELETE_DESTINATION', p_expected_updated_at, p_expected_name, 'UPLOADING', pg_catalog.clock_timestamp());
    SELECT COALESCE(pg_catalog.array_agg(di.storage_object_path ORDER BY di.storage_object_path), ARRAY[]::text[])
    INTO v_paths FROM public.destination_images di WHERE di.destination_id=p_destination_id;
    PERFORM bandoora_private.media_lock_paths(v_paths);
    FOR v_photo IN SELECT di.id, di.storage_object_path FROM public.destination_images AS di
        WHERE di.destination_id = p_destination_id ORDER BY di.storage_object_path FOR UPDATE
    LOOP
        PERFORM bandoora_private.media_lock_path(v_photo.storage_object_path);
        DELETE FROM public.destination_images WHERE id = v_photo.id;
        v_job := bandoora_private.media_enqueue_cleanup(p_operation_id, p_destination_id, v_photo.storage_object_path);
        UPDATE bandoora_private.destination_image_operations op SET cleanup_job_id=v_job
        WHERE op.operation_id=p_operation_id;
        v_count := v_count + 1;
    END LOOP;
    DELETE FROM public.destinations WHERE id = p_destination_id;
    UPDATE bandoora_private.destination_image_operations SET state = 'COMMITTED', updated_at = pg_catalog.now()
    WHERE operation_id = p_operation_id;
    RETURN pg_catalog.jsonb_build_object('state', 'COMMITTED', 'media_jobs_created', v_count);
END;
$function$;
ALTER FUNCTION public.delete_archived_destination_with_media(uuid, uuid, timestamptz, text) OWNER TO postgres;

CREATE OR REPLACE FUNCTION public.get_destination_media_operation(p_operation_id uuid)
RETURNS jsonb
LANGUAGE plpgsql SECURITY DEFINER SET search_path = ''
AS $function$
DECLARE v_actor uuid := bandoora_private.media_assert_admin(); v_op bandoora_private.destination_image_operations%ROWTYPE;
BEGIN
    IF p_operation_id IS NULL THEN RAISE EXCEPTION 'Operation id is required' USING ERRCODE = '22023'; END IF;
    SELECT * INTO v_op FROM bandoora_private.destination_image_operations AS op
    WHERE op.operation_id = p_operation_id AND op.actor_user_id = v_actor;
    IF NOT FOUND THEN RETURN pg_catalog.jsonb_build_object('state', 'UNAVAILABLE'); END IF;
    RETURN pg_catalog.jsonb_build_object('operation_id', v_op.operation_id, 'destination_id', v_op.destination_id,
        'action', v_op.action, 'state', v_op.state, 'metadata_id', v_op.result_metadata_id,
        'cleanup_job_id', v_op.cleanup_job_id, 'expires_at', v_op.expires_at);
END;
$function$;
ALTER FUNCTION public.get_destination_media_operation(uuid) OWNER TO postgres;

CREATE OR REPLACE FUNCTION public.destination_media_cleanup_status(p_destination_id uuid)
RETURNS jsonb
LANGUAGE plpgsql SECURITY DEFINER SET search_path = ''
AS $function$
DECLARE v_actor uuid := bandoora_private.media_assert_admin();
BEGIN
    IF p_destination_id IS NULL THEN RAISE EXCEPTION 'Destination id is required' USING ERRCODE = '22023'; END IF;
    RETURN pg_catalog.jsonb_build_object('jobs', COALESCE((
        SELECT pg_catalog.jsonb_agg(pg_catalog.jsonb_build_object('job_id', j.job_id, 'state', j.state,
            'attempts', j.attempts, 'last_error_code', j.last_error_code, 'created_at', j.created_at)
        ORDER BY j.created_at)
        FROM bandoora_private.destination_media_cleanup_jobs AS j
        WHERE j.destination_id = p_destination_id
          AND EXISTS (SELECT 1 FROM bandoora_private.destination_image_operations AS op
            WHERE op.operation_id = j.operation_id AND op.actor_user_id = v_actor)
    ), '[]'::jsonb));
END;
$function$;
ALTER FUNCTION public.destination_media_cleanup_status(uuid) OWNER TO postgres;

CREATE OR REPLACE FUNCTION public.retry_destination_media_cleanup(p_job_id uuid)
RETURNS jsonb
LANGUAGE plpgsql SECURITY DEFINER SET search_path = ''
AS $function$
DECLARE v_actor uuid := bandoora_private.media_assert_admin(); v_job bandoora_private.destination_media_cleanup_jobs%ROWTYPE; v_path text;
BEGIN
    IF p_job_id IS NULL THEN RAISE EXCEPTION 'Cleanup job id is required' USING ERRCODE = '22023'; END IF;
    SELECT j.object_path INTO v_path FROM bandoora_private.destination_media_cleanup_jobs j WHERE j.job_id=p_job_id;
    IF NOT FOUND THEN RETURN pg_catalog.jsonb_build_object('state','UNAVAILABLE'); END IF;
    PERFORM bandoora_private.media_lock_path(v_path);
    SELECT * INTO v_job FROM bandoora_private.destination_media_cleanup_jobs AS j WHERE j.job_id = p_job_id FOR UPDATE;
    IF NOT FOUND OR NOT EXISTS (SELECT 1 FROM bandoora_private.destination_image_operations AS op
        WHERE op.operation_id = v_job.operation_id AND op.actor_user_id = v_actor) THEN
        RETURN pg_catalog.jsonb_build_object('state', 'UNAVAILABLE');
    END IF;
    IF EXISTS (SELECT 1 FROM public.destination_images AS di WHERE di.storage_object_path = v_job.object_path) THEN
        UPDATE bandoora_private.destination_media_cleanup_jobs SET state = 'BLOCKED_REFERENCE', claim_token = NULL, lease_until = NULL
        WHERE job_id = p_job_id;
        RETURN pg_catalog.jsonb_build_object('state', 'BLOCKED_REFERENCE');
    END IF;
    IF v_job.state NOT IN ('FAILED_REVIEW', 'RETRY', 'PENDING') THEN RETURN pg_catalog.jsonb_build_object('state', v_job.state); END IF;
    UPDATE bandoora_private.destination_media_cleanup_jobs
    SET state = 'PENDING', attempts = 0, retry_generation = retry_generation + 1,
        next_attempt_at = pg_catalog.now(), claim_token = NULL, lease_until = NULL, last_error_code = NULL
    WHERE job_id = p_job_id;
    RETURN pg_catalog.jsonb_build_object('state', 'PENDING');
END;
$function$;
ALTER FUNCTION public.retry_destination_media_cleanup(uuid) OWNER TO postgres;

CREATE OR REPLACE FUNCTION public.claim_destination_media_cleanup_jobs(p_batch_size integer DEFAULT 5)
RETURNS TABLE(job_id uuid, bucket_id text, object_path text, claim_token uuid)
LANGUAGE plpgsql SECURITY DEFINER SET search_path = ''
AS $function$
DECLARE
    v_job bandoora_private.destination_media_cleanup_jobs%ROWTYPE;
    v_operation record;
    v_candidate record;
    v_expiry_destination uuid;
    v_paths text[] := ARRAY[]::text[];
    v_candidate_ids uuid[] := ARRAY[]::uuid[];
BEGIN
    IF auth.role() IS DISTINCT FROM 'service_role' THEN RAISE EXCEPTION 'Worker authorization required' USING ERRCODE = '42501'; END IF;
    IF p_batch_size IS NULL OR p_batch_size < 1 OR p_batch_size > 10 THEN RAISE EXCEPTION 'Invalid batch size' USING ERRCODE = '22023'; END IF;
    IF NOT EXISTS (SELECT 1 FROM bandoora_private.media_lifecycle_control AS c
        WHERE c.singleton AND c.worker_enabled AND c.write_boundary_enforced) THEN RETURN; END IF;

    -- Expired operations become cleanup jobs only after the lease expires. Stage C's
    -- Storage INSERT policy rejects both an expired op at upload start and completion.
    -- Expiry pass follows destination -> operation -> path -> job order.
    FOR v_expiry_destination IN SELECT DISTINCT op.destination_id FROM bandoora_private.destination_image_operations op
        WHERE op.state='UPLOADING' AND op.action IN ('ADD','REPLACE') AND op.expires_at<=pg_catalog.clock_timestamp()
        ORDER BY op.destination_id LIMIT 25
    LOOP
        PERFORM 1 FROM public.destinations d WHERE d.id=v_expiry_destination FOR UPDATE;
        FOR v_operation IN SELECT op.* FROM bandoora_private.destination_image_operations op
            WHERE op.destination_id=v_expiry_destination AND op.state='UPLOADING'
              AND op.action IN ('ADD','REPLACE') AND op.expires_at<=pg_catalog.clock_timestamp()
            ORDER BY op.operation_id FOR UPDATE SKIP LOCKED
        LOOP
            PERFORM bandoora_private.media_lock_paths(ARRAY[v_operation.new_object_path]);
            IF NOT EXISTS (SELECT 1 FROM public.destination_images di WHERE di.storage_object_path=v_operation.new_object_path) THEN
                v_job := bandoora_private.media_enqueue_cleanup(v_operation.operation_id,v_operation.destination_id,v_operation.new_object_path);
                UPDATE bandoora_private.destination_image_operations SET state='EXPIRED',cleanup_job_id=v_job,updated_at=pg_catalog.now()
                WHERE operation_id=v_operation.operation_id;
            ELSE
                UPDATE bandoora_private.destination_image_operations SET state='CONFLICTED',updated_at=pg_catalog.now()
                WHERE operation_id=v_operation.operation_id;
            END IF;
        END LOOP;
    END LOOP;

    -- Discover one bounded batch without row locks, lock every path in lexical
    -- order, then lock/recheck job rows in that same path/job order. This avoids
    -- overlapping workers taking a job before a path another worker already owns.
    FOR v_candidate IN SELECT j.job_id,j.object_path FROM bandoora_private.destination_media_cleanup_jobs j
        WHERE j.attempts<8 AND ((j.state IN ('PENDING','RETRY') AND j.next_attempt_at<=pg_catalog.clock_timestamp())
            OR (j.state='PROCESSING' AND j.lease_until<=pg_catalog.clock_timestamp()))
        ORDER BY j.object_path,j.job_id LIMIT p_batch_size
    LOOP
        v_paths := pg_catalog.array_append(v_paths, v_candidate.object_path);
        v_candidate_ids := pg_catalog.array_append(v_candidate_ids, v_candidate.job_id);
    END LOOP;
    PERFORM bandoora_private.media_lock_paths(v_paths);
    FOR v_candidate IN SELECT j.job_id,j.object_path FROM bandoora_private.destination_media_cleanup_jobs j
        WHERE j.job_id = ANY(COALESCE(v_candidate_ids, ARRAY[]::uuid[]))
        ORDER BY j.object_path,j.job_id
    LOOP
        SELECT * INTO v_job FROM bandoora_private.destination_media_cleanup_jobs j WHERE j.job_id=v_candidate.job_id FOR UPDATE;
        IF NOT FOUND OR v_job.attempts>=8 OR NOT ((v_job.state IN ('PENDING','RETRY') AND v_job.next_attempt_at<=pg_catalog.clock_timestamp())
            OR (v_job.state='PROCESSING' AND v_job.lease_until<=pg_catalog.clock_timestamp())) THEN CONTINUE; END IF;
        IF EXISTS (SELECT 1 FROM public.destination_images di WHERE di.storage_object_path=v_job.object_path) THEN
            UPDATE bandoora_private.destination_media_cleanup_jobs SET state='BLOCKED_REFERENCE',claim_token=NULL,lease_until=NULL
            WHERE job_id=v_job.job_id;
            CONTINUE;
        END IF;
        UPDATE bandoora_private.destination_media_cleanup_jobs
        SET state='PROCESSING',attempts=attempts+1,claim_token=pg_catalog.gen_random_uuid(),
            lease_until=pg_catalog.clock_timestamp()+interval '3 minutes'
        WHERE destination_media_cleanup_jobs.job_id=v_job.job_id
        RETURNING destination_media_cleanup_jobs.job_id,destination_media_cleanup_jobs.bucket_id,
            destination_media_cleanup_jobs.object_path,destination_media_cleanup_jobs.claim_token
        INTO job_id,bucket_id,object_path,claim_token;
        RETURN NEXT;
    END LOOP;
    UPDATE bandoora_private.destination_media_cleanup_jobs
    SET state = 'FAILED_REVIEW', claim_token = NULL, lease_until = NULL, last_error_code = COALESCE(last_error_code, 'RetryLimit')
    WHERE attempts >= 8 AND state IN ('PENDING', 'RETRY', 'PROCESSING')
      AND (state <> 'PROCESSING' OR lease_until <= pg_catalog.clock_timestamp());
END;
$function$;
ALTER FUNCTION public.claim_destination_media_cleanup_jobs(integer) OWNER TO postgres;

CREATE OR REPLACE FUNCTION public.complete_destination_media_cleanup(p_job_id uuid, p_claim_token uuid)
RETURNS boolean
LANGUAGE plpgsql SECURITY DEFINER SET search_path = ''
AS $function$
DECLARE v_path text;
BEGIN
    IF auth.role() IS DISTINCT FROM 'service_role' THEN RAISE EXCEPTION 'Worker authorization required' USING ERRCODE = '42501'; END IF;
    IF p_job_id IS NULL OR p_claim_token IS NULL THEN RAISE EXCEPTION 'Job id and claim token are required' USING ERRCODE = '22023'; END IF;
    SELECT j.object_path INTO v_path FROM bandoora_private.destination_media_cleanup_jobs j WHERE j.job_id=p_job_id;
    IF NOT FOUND THEN RETURN false; END IF;
    PERFORM bandoora_private.media_lock_path(v_path);
    PERFORM 1 FROM bandoora_private.destination_media_cleanup_jobs j
    WHERE j.job_id=p_job_id AND j.state='PROCESSING' AND j.claim_token=p_claim_token
      AND j.lease_until>pg_catalog.clock_timestamp() FOR UPDATE;
    IF NOT FOUND THEN RETURN false; END IF;
    IF EXISTS (SELECT 1 FROM public.destination_images AS di WHERE di.storage_object_path = v_path) THEN
        UPDATE bandoora_private.destination_media_cleanup_jobs SET state = 'BLOCKED_REFERENCE', claim_token = NULL, lease_until = NULL
        WHERE job_id = p_job_id;
        RETURN false;
    END IF;
    UPDATE bandoora_private.destination_media_cleanup_jobs
    SET state = 'COMPLETE', completed_at = pg_catalog.now(), claim_token = NULL, lease_until = NULL, last_error_code = NULL
    WHERE job_id = p_job_id;
    RETURN true;
END;
$function$;
ALTER FUNCTION public.complete_destination_media_cleanup(uuid, uuid) OWNER TO postgres;

CREATE OR REPLACE FUNCTION public.fail_destination_media_cleanup(p_job_id uuid, p_claim_token uuid, p_error_code text)
RETURNS text
LANGUAGE plpgsql SECURITY DEFINER SET search_path = ''
AS $function$
DECLARE v_attempt smallint; v_state text;
BEGIN
    IF auth.role() IS DISTINCT FROM 'service_role' THEN RAISE EXCEPTION 'Worker authorization required' USING ERRCODE = '42501'; END IF;
    IF p_job_id IS NULL OR p_claim_token IS NULL THEN RAISE EXCEPTION 'Job id and claim token are required' USING ERRCODE = '22023'; END IF;
    IF p_error_code IS NULL OR p_error_code !~ '^[A-Za-z][A-Za-z0-9_]{0,63}$' THEN p_error_code := 'StorageFailure'; END IF;
    UPDATE bandoora_private.destination_media_cleanup_jobs AS j
    SET state = CASE WHEN j.attempts >= 8 THEN 'FAILED_REVIEW' ELSE 'RETRY' END,
        next_attempt_at = pg_catalog.clock_timestamp() + pg_catalog.make_interval(mins => LEAST(360, (2 ^ LEAST(j.attempts, 8))::integer)),
        claim_token = NULL, lease_until = NULL, last_error_code = p_error_code
    WHERE j.job_id = p_job_id AND j.state = 'PROCESSING' AND j.claim_token = p_claim_token
      AND j.lease_until > pg_catalog.clock_timestamp()
    RETURNING j.attempts, j.state INTO v_attempt, v_state;
    RETURN COALESCE(v_state, 'STALE_CLAIM');
END;
$function$;
ALTER FUNCTION public.fail_destination_media_cleanup(uuid, uuid, text) OWNER TO postgres;

CREATE OR REPLACE FUNCTION bandoora_private.require_main_photo_for_publication()
RETURNS trigger LANGUAGE plpgsql SECURITY DEFINER SET search_path = ''
AS $function$
DECLARE v_was_published boolean := false; v_has_valid_main boolean;
BEGIN
    IF TG_OP = 'UPDATE' THEN
        v_was_published := OLD.publication_status = 'PUBLISHED';
    END IF;
    IF NEW.publication_status = 'PUBLISHED' AND NOT v_was_published THEN
        -- Destination UPDATE already owns the parent row. Lock the MAIN tuple
        -- in the same destination -> metadata order as RPCs; this fresh locking
        -- read closes the Stage A legacy-delete race after waiting on the parent.
        SELECT EXISTS (
            SELECT di.id FROM public.destination_images AS di
            JOIN storage.objects AS o ON o.bucket_id='bandoora-destination-images' AND o.name=di.storage_object_path
            WHERE di.destination_id=NEW.id AND di.image_kind='MAIN' AND di.slot=0
              AND pg_catalog.lower(o.metadata->>'mimetype')='image/jpeg'
              AND (o.metadata->>'size') ~ '^[0-9]+$'
              AND (o.metadata->>'size')::bigint BETWEEN 1 AND 4194304
            FOR UPDATE OF di
        ) INTO v_has_valid_main;
        IF NOT v_has_valid_main THEN
            RAISE EXCEPTION 'A valid main photo is required before publication' USING ERRCODE = '23514';
        END IF;
    END IF;
    RETURN NEW;
END;
$function$;
ALTER FUNCTION bandoora_private.require_main_photo_for_publication() OWNER TO postgres;
CREATE TRIGGER destinations_require_main_photo_for_publication
    BEFORE INSERT OR UPDATE OF publication_status ON public.destinations
    FOR EACH ROW EXECUTE FUNCTION bandoora_private.require_main_photo_for_publication();

-- Private helpers are callable only by postgres-owned functions/triggers.
REVOKE ALL ON FUNCTION bandoora_private.media_assert_admin() FROM PUBLIC, anon, authenticated, service_role;
REVOKE ALL ON FUNCTION bandoora_private.media_lock_path(text) FROM PUBLIC, anon, authenticated, service_role;
REVOKE ALL ON FUNCTION bandoora_private.media_lock_paths(text[]) FROM PUBLIC, anon, authenticated, service_role;
REVOKE ALL ON FUNCTION bandoora_private.media_path_valid(uuid, uuid, text) FROM PUBLIC, anon, authenticated, service_role;
REVOKE ALL ON FUNCTION bandoora_private.media_enqueue_cleanup(uuid, uuid, text) FROM PUBLIC, anon, authenticated, service_role;
REVOKE ALL ON FUNCTION bandoora_private.destination_image_tombstone_guard() FROM PUBLIC, anon, authenticated, service_role;
REVOKE ALL ON FUNCTION bandoora_private.destination_image_published_main_delete_guard() FROM PUBLIC, anon, authenticated, service_role;
REVOKE ALL ON FUNCTION bandoora_private.require_main_photo_for_publication() FROM PUBLIC, anon, authenticated, service_role;
REVOKE ALL ON FUNCTION bandoora_private.destination_upload_is_active(text) FROM PUBLIC, anon, service_role;
GRANT EXECUTE ON FUNCTION bandoora_private.destination_upload_is_active(text) TO authenticated;

REVOKE ALL ON FUNCTION public.begin_destination_image_operation(uuid, uuid, text, text, smallint, uuid, text, text) FROM PUBLIC, anon, authenticated, service_role;
REVOKE ALL ON FUNCTION public.finish_destination_image_operation(uuid) FROM PUBLIC, anon, authenticated, service_role;
REVOKE ALL ON FUNCTION public.remove_destination_image(uuid, uuid, text, smallint, uuid, text) FROM PUBLIC, anon, authenticated, service_role;
REVOKE ALL ON FUNCTION public.delete_archived_destination_with_media(uuid, uuid, timestamptz, text) FROM PUBLIC, anon, authenticated, service_role;
REVOKE ALL ON FUNCTION public.get_destination_media_operation(uuid) FROM PUBLIC, anon, authenticated, service_role;
REVOKE ALL ON FUNCTION public.destination_media_cleanup_status(uuid) FROM PUBLIC, anon, authenticated, service_role;
REVOKE ALL ON FUNCTION public.retry_destination_media_cleanup(uuid) FROM PUBLIC, anon, authenticated, service_role;
REVOKE ALL ON FUNCTION public.claim_destination_media_cleanup_jobs(integer) FROM PUBLIC, anon, authenticated, service_role;
REVOKE ALL ON FUNCTION public.complete_destination_media_cleanup(uuid, uuid) FROM PUBLIC, anon, authenticated, service_role;
REVOKE ALL ON FUNCTION public.fail_destination_media_cleanup(uuid, uuid, text) FROM PUBLIC, anon, authenticated, service_role;
GRANT EXECUTE ON FUNCTION public.begin_destination_image_operation(uuid, uuid, text, text, smallint, uuid, text, text),
    public.finish_destination_image_operation(uuid), public.remove_destination_image(uuid, uuid, text, smallint, uuid, text),
    public.delete_archived_destination_with_media(uuid, uuid, timestamptz, text), public.get_destination_media_operation(uuid),
    public.destination_media_cleanup_status(uuid), public.retry_destination_media_cleanup(uuid) TO authenticated;
GRANT EXECUTE ON FUNCTION public.claim_destination_media_cleanup_jobs(integer),
    public.complete_destination_media_cleanup(uuid, uuid), public.fail_destination_media_cleanup(uuid, uuid, text)
    TO service_role;

COMMIT;
