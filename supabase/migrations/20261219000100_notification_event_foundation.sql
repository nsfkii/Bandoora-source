-- Phase 4.2B.1: shared public notification feed and private dispatch foundation.
-- PREPARED LOCALLY ONLY. Not executed against the hosted project.
-- Firebase is used for FCM transport only; event truth remains in Supabase/Postgres.

BEGIN;

CREATE SCHEMA IF NOT EXISTS bandoora_private;
REVOKE ALL ON SCHEMA bandoora_private FROM PUBLIC, anon, authenticated, service_role;

-- Deliberately stores only generic server-owned copy and stable UUID references.
-- No destination name/content/photo data is copied into notification rows.
-- No FK is used for destination_id so a deleted destination can leave a safe,
-- non-actionable historical notification in the shared feed.
CREATE TABLE public.notification_events (
    id uuid PRIMARY KEY DEFAULT pg_catalog.gen_random_uuid(),
    event_type text NOT NULL,
    destination_id uuid NOT NULL,
    title text NOT NULL,
    message text NOT NULL,
    source_version timestamptz NOT NULL,
    created_at timestamptz NOT NULL DEFAULT pg_catalog.clock_timestamp(),
    CONSTRAINT notification_events_type_valid
        CHECK (event_type IN ('DESTINATION_PUBLISHED_FIRST', 'DESTINATION_FEATURED_ADDED')),
    CONSTRAINT notification_events_copy_server_owned
        CHECK (
            (event_type = 'DESTINATION_PUBLISHED_FIRST'
                AND title = 'Destinasi baru di Bandoora'
                AND message = 'Temukan destinasi terbaru di Bandoora.')
            OR
            (event_type = 'DESTINATION_FEATURED_ADDED'
                AND title = 'Destinasi Unggulan baru'
                AND message = 'Destinasi pilihan baru ditambahkan ke Unggulan Bandoora.')
        )
);
CREATE UNIQUE INDEX notification_events_first_publication_once_idx
    ON public.notification_events (destination_id)
    WHERE event_type = 'DESTINATION_PUBLISHED_FIRST';
CREATE UNIQUE INDEX notification_events_feature_transition_once_idx
    ON public.notification_events (destination_id, source_version)
    WHERE event_type = 'DESTINATION_FEATURED_ADDED';
CREATE INDEX notification_events_feed_idx
    ON public.notification_events (created_at DESC, id DESC);

CREATE TABLE bandoora_private.notification_dispatch_jobs (
    event_id uuid PRIMARY KEY REFERENCES public.notification_events(id) ON DELETE CASCADE,
    state text NOT NULL DEFAULT 'PENDING',
    attempts smallint NOT NULL DEFAULT 0,
    next_attempt_at timestamptz NOT NULL DEFAULT pg_catalog.clock_timestamp(),
    lease_until timestamptz,
    claim_token uuid,
    recipients_snapshotted_at timestamptz,
    last_error_code text,
    created_at timestamptz NOT NULL DEFAULT pg_catalog.clock_timestamp(),
    completed_at timestamptz,
    CONSTRAINT notification_dispatch_state_valid
        CHECK (state IN ('PENDING', 'PROCESSING', 'RETRY', 'COMPLETE', 'FAILED_REVIEW')),
    CONSTRAINT notification_dispatch_attempts_bounded CHECK (attempts BETWEEN 0 AND 100),
    CONSTRAINT notification_dispatch_error_code_safe
        CHECK (last_error_code IS NULL OR last_error_code ~ '^[A-Za-z][A-Za-z0-9_]{0,63}$')
);
CREATE INDEX notification_dispatch_due_idx
    ON bandoora_private.notification_dispatch_jobs (next_attempt_at, created_at)
    WHERE state IN ('PENDING', 'RETRY');

-- One row per installation; FCM token is private credential-like routing data.
-- Direct table access is revoked from every API role, including service_role;
-- approved SECURITY DEFINER RPCs are the only client/worker boundary.
CREATE TABLE bandoora_private.notification_push_subscriptions (
    installation_id uuid PRIMARY KEY,
    user_id uuid REFERENCES auth.users(id) ON DELETE CASCADE,
    recipient_role text NOT NULL,
    fcm_token text NOT NULL UNIQUE,
    push_enabled boolean NOT NULL DEFAULT true,
    created_at timestamptz NOT NULL DEFAULT pg_catalog.clock_timestamp(),
    updated_at timestamptz NOT NULL DEFAULT pg_catalog.clock_timestamp(),
    last_seen_at timestamptz NOT NULL DEFAULT pg_catalog.clock_timestamp(),
    CONSTRAINT notification_push_role_valid CHECK (recipient_role IN ('GUEST', 'USER')),
    CONSTRAINT notification_push_identity_role_valid CHECK (
        (recipient_role = 'GUEST' AND user_id IS NULL)
        OR (recipient_role = 'USER' AND user_id IS NOT NULL)
    ),
    CONSTRAINT notification_push_token_length CHECK (pg_catalog.length(fcm_token) BETWEEN 32 AND 4096)
);
CREATE INDEX notification_push_eligible_idx
    ON bandoora_private.notification_push_subscriptions (recipient_role, user_id)
    WHERE push_enabled;

CREATE TABLE bandoora_private.notification_deliveries (
    event_id uuid NOT NULL REFERENCES public.notification_events(id) ON DELETE CASCADE,
    installation_id uuid NOT NULL REFERENCES bandoora_private.notification_push_subscriptions(installation_id) ON DELETE CASCADE,
    state text NOT NULL DEFAULT 'PENDING',
    attempts smallint NOT NULL DEFAULT 0,
    next_attempt_at timestamptz NOT NULL DEFAULT pg_catalog.clock_timestamp(),
    lease_until timestamptz,
    claim_token uuid,
    fcm_message_name text,
    last_error_code text,
    sent_at timestamptz,
    created_at timestamptz NOT NULL DEFAULT pg_catalog.clock_timestamp(),
    updated_at timestamptz NOT NULL DEFAULT pg_catalog.clock_timestamp(),
    PRIMARY KEY (event_id, installation_id),
    CONSTRAINT notification_delivery_state_valid
        CHECK (state IN ('PENDING', 'PROCESSING', 'RETRY', 'SENT', 'SUPPRESSED', 'FAILED_REVIEW')),
    CONSTRAINT notification_delivery_attempts_bounded CHECK (attempts BETWEEN 0 AND 6),
    CONSTRAINT notification_delivery_error_code_safe
        CHECK (last_error_code IS NULL OR last_error_code ~ '^[A-Za-z][A-Za-z0-9_]{0,63}$')
);
CREATE INDEX notification_delivery_due_idx
    ON bandoora_private.notification_deliveries (event_id, next_attempt_at)
    WHERE state IN ('PENDING', 'RETRY');

ALTER TABLE public.notification_events ENABLE ROW LEVEL SECURITY;
ALTER TABLE bandoora_private.notification_dispatch_jobs ENABLE ROW LEVEL SECURITY;
ALTER TABLE bandoora_private.notification_push_subscriptions ENABLE ROW LEVEL SECURITY;
ALTER TABLE bandoora_private.notification_deliveries ENABLE ROW LEVEL SECURITY;

REVOKE ALL PRIVILEGES ON TABLE public.notification_events
    FROM PUBLIC, anon, authenticated, service_role;
GRANT SELECT (id, event_type, destination_id, title, message, created_at)
    ON public.notification_events TO anon, authenticated;
CREATE POLICY notification_events_public_feed_read
    ON public.notification_events FOR SELECT TO anon, authenticated USING (true);

REVOKE ALL PRIVILEGES ON TABLE
    bandoora_private.notification_dispatch_jobs,
    bandoora_private.notification_push_subscriptions,
    bandoora_private.notification_deliveries
    FROM PUBLIC, anon, authenticated, service_role;

CREATE OR REPLACE FUNCTION bandoora_private.enqueue_notification_event(
    p_event_type text,
    p_destination_id uuid,
    p_source_version timestamptz
)
RETURNS void
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = ''
AS $function$
DECLARE
    v_event_id uuid;
    v_title text;
    v_message text;
BEGIN
    IF p_event_type = 'DESTINATION_PUBLISHED_FIRST' THEN
        v_title := 'Destinasi baru di Bandoora';
        v_message := 'Temukan destinasi terbaru di Bandoora.';
    ELSIF p_event_type = 'DESTINATION_FEATURED_ADDED' THEN
        v_title := 'Destinasi Unggulan baru';
        v_message := 'Destinasi pilihan baru ditambahkan ke Unggulan Bandoora.';
    ELSE
        RAISE EXCEPTION 'Unsupported notification event type';
    END IF;

    INSERT INTO public.notification_events (
        event_type, destination_id, title, message, source_version
    ) VALUES (
        p_event_type, p_destination_id, v_title, v_message, p_source_version
    )
    ON CONFLICT DO NOTHING
    RETURNING id INTO v_event_id;

    -- Event and durable dispatch row commit/rollback with the source destination write.
    IF v_event_id IS NOT NULL THEN
        INSERT INTO bandoora_private.notification_dispatch_jobs (event_id)
        VALUES (v_event_id);
    END IF;
END;
$function$;
ALTER FUNCTION bandoora_private.enqueue_notification_event(text, uuid, timestamptz) OWNER TO postgres;
REVOKE ALL ON FUNCTION bandoora_private.enqueue_notification_event(text, uuid, timestamptz)
    FROM PUBLIC, anon, authenticated, service_role;

CREATE OR REPLACE FUNCTION bandoora_private.capture_destination_notification_events()
RETURNS trigger
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = ''
AS $function$
BEGIN
    IF TG_OP = 'INSERT' THEN
        IF NEW.publication_status = 'PUBLISHED' THEN
            PERFORM bandoora_private.enqueue_notification_event(
                'DESTINATION_PUBLISHED_FIRST', NEW.id, NEW.updated_at
            );
        END IF;
        IF NEW.featured_order IS NOT NULL THEN
            PERFORM bandoora_private.enqueue_notification_event(
                'DESTINATION_FEATURED_ADDED', NEW.id, NEW.updated_at
            );
        END IF;
        RETURN NEW;
    END IF;

    IF TG_OP = 'UPDATE' THEN
        IF NEW.publication_status = 'PUBLISHED'
           AND OLD.publication_status IS DISTINCT FROM 'PUBLISHED' THEN
            PERFORM bandoora_private.enqueue_notification_event(
                'DESTINATION_PUBLISHED_FIRST', NEW.id, NEW.updated_at
            );
        END IF;
        IF OLD.featured_order IS NULL AND NEW.featured_order IS NOT NULL THEN
            PERFORM bandoora_private.enqueue_notification_event(
                'DESTINATION_FEATURED_ADDED', NEW.id, NEW.updated_at
            );
        END IF;
        RETURN NEW;
    END IF;
    RETURN NEW;
END;
$function$;
ALTER FUNCTION bandoora_private.capture_destination_notification_events() OWNER TO postgres;
REVOKE ALL ON FUNCTION bandoora_private.capture_destination_notification_events()
    FROM PUBLIC, anon, authenticated, service_role;

CREATE TRIGGER destinations_capture_notification_events
    AFTER INSERT OR UPDATE OF publication_status, featured_order ON public.destinations
    FOR EACH ROW EXECUTE FUNCTION bandoora_private.capture_destination_notification_events();

-- The client can only bind its current FCM token to the calling USER or to Guest.
-- An ADMIN call always disables this installation and never inserts/refreshes a token.
CREATE OR REPLACE FUNCTION public.set_notification_push_subscription(
    p_installation_id uuid,
    p_fcm_token text,
    p_push_enabled boolean
)
RETURNS text
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = ''
AS $function$
DECLARE
    v_actor uuid := auth.uid();
    v_actor_role text;
    v_recipient_role text;
    v_existing_user uuid;
    v_existing_enabled boolean;
BEGIN
    IF p_installation_id IS NULL OR p_push_enabled IS NULL THEN
        RAISE EXCEPTION 'Required subscription identity is missing' USING ERRCODE = '22023';
    END IF;

    IF v_actor IS NULL THEN
        v_recipient_role := 'GUEST';
    ELSE
        SELECT ur.role INTO v_actor_role
        FROM public.user_roles AS ur
        WHERE ur.user_id = v_actor;
        IF v_actor_role = 'ADMIN' THEN
            UPDATE bandoora_private.notification_push_subscriptions AS s
               SET push_enabled = false, updated_at = pg_catalog.clock_timestamp(), last_seen_at = pg_catalog.clock_timestamp()
             WHERE s.installation_id = p_installation_id;
            RETURN 'ADMIN_EXCLUDED';
        END IF;
        IF v_actor_role IS DISTINCT FROM 'USER' THEN
            RAISE EXCEPTION 'Eligible USER session required' USING ERRCODE = '42501';
        END IF;
        v_recipient_role := 'USER';
    END IF;

    SELECT s.user_id, s.push_enabled INTO v_existing_user, v_existing_enabled
    FROM bandoora_private.notification_push_subscriptions AS s
    WHERE s.installation_id = p_installation_id
    FOR UPDATE;

    IF NOT p_push_enabled THEN
        IF FOUND AND (
            v_existing_user IS NOT DISTINCT FROM v_actor
            OR v_actor_role = 'ADMIN'
            OR (p_fcm_token IS NOT NULL AND p_fcm_token = (
                SELECT s.fcm_token FROM bandoora_private.notification_push_subscriptions AS s
                WHERE s.installation_id = p_installation_id
            ))
        ) THEN
            UPDATE bandoora_private.notification_push_subscriptions AS s
               SET push_enabled = false, updated_at = pg_catalog.clock_timestamp(), last_seen_at = pg_catalog.clock_timestamp()
             WHERE s.installation_id = p_installation_id;
        END IF;
        RETURN 'DISABLED';
    END IF;

    IF p_fcm_token IS NULL OR pg_catalog.length(p_fcm_token) NOT BETWEEN 32 AND 4096
       OR p_fcm_token ~ '[[:space:]]' THEN
        RAISE EXCEPTION 'Invalid push token' USING ERRCODE = '22023';
    END IF;
    IF FOUND AND v_existing_user IS DISTINCT FROM v_actor AND v_existing_enabled
       AND p_fcm_token IS DISTINCT FROM (
            SELECT s.fcm_token FROM bandoora_private.notification_push_subscriptions AS s
            WHERE s.installation_id = p_installation_id
       ) THEN
        RAISE EXCEPTION 'Installation is already bound to another active identity' USING ERRCODE = '42501';
    END IF;

    INSERT INTO bandoora_private.notification_push_subscriptions AS current_subscription (
        installation_id, user_id, recipient_role, fcm_token, push_enabled
    ) VALUES (
        p_installation_id, v_actor, v_recipient_role, p_fcm_token, true
    )
    ON CONFLICT (installation_id) DO UPDATE
       SET user_id = EXCLUDED.user_id,
           recipient_role = EXCLUDED.recipient_role,
           fcm_token = EXCLUDED.fcm_token,
           push_enabled = true,
           updated_at = pg_catalog.clock_timestamp(),
           last_seen_at = pg_catalog.clock_timestamp()
     WHERE current_subscription.user_id IS NOT DISTINCT FROM EXCLUDED.user_id
        OR current_subscription.push_enabled = false
        OR current_subscription.fcm_token = EXCLUDED.fcm_token;

    IF NOT FOUND THEN
        RAISE EXCEPTION 'Installation binding conflict' USING ERRCODE = '42501';
    END IF;
    RETURN 'ENABLED';
END;
$function$;
ALTER FUNCTION public.set_notification_push_subscription(uuid, text, boolean) OWNER TO postgres;
REVOKE ALL ON FUNCTION public.set_notification_push_subscription(uuid, text, boolean)
    FROM PUBLIC, anon, authenticated, service_role;
GRANT EXECUTE ON FUNCTION public.set_notification_push_subscription(uuid, text, boolean)
    TO anon, authenticated;

-- Worker API is exposed through SECURITY DEFINER RPCs only. The service_role key
-- stays in the Edge Function environment; no client table grants are introduced.
CREATE OR REPLACE FUNCTION public.claim_notification_dispatch_jobs(p_batch_size integer)
RETURNS TABLE (
    event_id uuid,
    claim_token uuid,
    event_type text,
    destination_id uuid,
    title text,
    message text,
    created_at timestamptz
)
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = ''
AS $function$
BEGIN
    IF p_batch_size IS NULL OR p_batch_size NOT BETWEEN 1 AND 10 THEN
        RAISE EXCEPTION 'Invalid notification batch size' USING ERRCODE = '22023';
    END IF;
    UPDATE bandoora_private.notification_dispatch_jobs AS j
       SET state = 'FAILED_REVIEW', last_error_code = 'DispatchRetryLimitReached',
           lease_until = NULL, claim_token = NULL, completed_at = pg_catalog.clock_timestamp()
     WHERE j.attempts >= 100
       AND (j.state IN ('PENDING', 'RETRY')
         OR (j.state = 'PROCESSING' AND j.lease_until <= pg_catalog.clock_timestamp()));
    RETURN QUERY
    WITH candidates AS (
        SELECT j.event_id
        FROM bandoora_private.notification_dispatch_jobs AS j
        WHERE (
            j.state IN ('PENDING', 'RETRY')
            OR (j.state = 'PROCESSING' AND j.lease_until <= pg_catalog.clock_timestamp())
        )
          AND j.next_attempt_at <= pg_catalog.clock_timestamp()
          AND j.attempts < 100
        ORDER BY j.next_attempt_at, j.created_at, j.event_id
        FOR UPDATE SKIP LOCKED
        LIMIT p_batch_size
    ), claimed AS (
        UPDATE bandoora_private.notification_dispatch_jobs AS j
           SET state = 'PROCESSING',
               attempts = j.attempts + 1,
               claim_token = pg_catalog.gen_random_uuid(),
               lease_until = pg_catalog.clock_timestamp() + interval '3 minutes',
               last_error_code = NULL
          FROM candidates AS c
         WHERE j.event_id = c.event_id
        RETURNING j.event_id, j.claim_token
    )
    SELECT c.event_id, c.claim_token, e.event_type, e.destination_id,
           e.title, e.message, e.created_at
    FROM claimed AS c
    JOIN public.notification_events AS e ON e.id = c.event_id;
END;
$function$;
ALTER FUNCTION public.claim_notification_dispatch_jobs(integer) OWNER TO postgres;
REVOKE ALL ON FUNCTION public.claim_notification_dispatch_jobs(integer)
    FROM PUBLIC, anon, authenticated, service_role;
GRANT EXECUTE ON FUNCTION public.claim_notification_dispatch_jobs(integer) TO service_role;

CREATE OR REPLACE FUNCTION public.prepare_notification_delivery_targets(
    p_event_id uuid,
    p_claim_token uuid
)
RETURNS boolean
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = ''
AS $function$
DECLARE
    v_snapshot timestamptz;
    v_target_count integer;
BEGIN
    SELECT j.recipients_snapshotted_at INTO v_snapshot
    FROM bandoora_private.notification_dispatch_jobs AS j
    WHERE j.event_id = p_event_id
      AND j.state = 'PROCESSING'
      AND j.claim_token = p_claim_token
      AND j.lease_until > pg_catalog.clock_timestamp()
    FOR UPDATE;
    IF NOT FOUND THEN RETURN false; END IF;

    -- The feed event may outlive its destination, but no push is sent after the
    -- destination stops being public. The client repeats this check on tap.
    IF NOT EXISTS (
        SELECT 1 FROM public.destinations AS d
        JOIN public.notification_events AS e ON e.destination_id = d.id
        WHERE e.id = p_event_id AND d.publication_status = 'PUBLISHED'
    ) THEN
        UPDATE bandoora_private.notification_deliveries AS d
           SET state = 'SUPPRESSED', claim_token = NULL, lease_until = NULL,
               last_error_code = 'DestinationNotPublic', updated_at = pg_catalog.clock_timestamp()
         WHERE d.event_id = p_event_id AND d.state IN ('PENDING', 'RETRY', 'PROCESSING');
        UPDATE bandoora_private.notification_dispatch_jobs AS j
           SET state = 'COMPLETE', completed_at = pg_catalog.clock_timestamp(),
               lease_until = NULL, claim_token = NULL
         WHERE j.event_id = p_event_id AND j.claim_token = p_claim_token;
        RETURN false;
    END IF;

    IF v_snapshot IS NULL THEN
        INSERT INTO bandoora_private.notification_deliveries (event_id, installation_id)
        SELECT p_event_id, s.installation_id
        FROM bandoora_private.notification_push_subscriptions AS s
        LEFT JOIN public.user_roles AS ur ON ur.user_id = s.user_id
        WHERE s.push_enabled
          AND (
            (s.recipient_role = 'GUEST' AND s.user_id IS NULL)
            OR (s.recipient_role = 'USER' AND s.user_id IS NOT NULL AND ur.role = 'USER')
          )
        ON CONFLICT (event_id, installation_id) DO NOTHING;

        UPDATE bandoora_private.notification_dispatch_jobs AS j
           SET recipients_snapshotted_at = pg_catalog.clock_timestamp()
         WHERE j.event_id = p_event_id;
    END IF;

    SELECT pg_catalog.count(*) INTO v_target_count
    FROM bandoora_private.notification_deliveries AS d
    WHERE d.event_id = p_event_id;
    IF v_target_count = 0 THEN
        UPDATE bandoora_private.notification_dispatch_jobs AS j
           SET state = 'COMPLETE', completed_at = pg_catalog.clock_timestamp(),
               lease_until = NULL, claim_token = NULL
         WHERE j.event_id = p_event_id AND j.claim_token = p_claim_token;
        RETURN false;
    END IF;
    RETURN true;
END;
$function$;
ALTER FUNCTION public.prepare_notification_delivery_targets(uuid, uuid) OWNER TO postgres;
REVOKE ALL ON FUNCTION public.prepare_notification_delivery_targets(uuid, uuid)
    FROM PUBLIC, anon, authenticated, service_role;
GRANT EXECUTE ON FUNCTION public.prepare_notification_delivery_targets(uuid, uuid) TO service_role;

CREATE OR REPLACE FUNCTION public.claim_notification_delivery_targets(
    p_event_id uuid,
    p_event_claim_token uuid,
    p_batch_size integer
)
RETURNS TABLE (
    installation_id uuid,
    fcm_token text,
    recipient_user_id uuid,
    recipient_role text,
    delivery_claim_token uuid,
    delivery_attempt smallint
)
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = ''
AS $function$
BEGIN
    IF p_batch_size IS NULL OR p_batch_size NOT BETWEEN 1 AND 100 THEN
        RAISE EXCEPTION 'Invalid delivery batch size' USING ERRCODE = '22023';
    END IF;
    IF NOT EXISTS (
        SELECT 1 FROM bandoora_private.notification_dispatch_jobs AS j
        WHERE j.event_id = p_event_id AND j.state = 'PROCESSING'
          AND j.claim_token = p_event_claim_token
          AND j.lease_until > pg_catalog.clock_timestamp()
    ) THEN RETURN; END IF;

    UPDATE bandoora_private.notification_deliveries AS d
       SET state = 'SUPPRESSED', claim_token = NULL, lease_until = NULL,
           last_error_code = 'RecipientNotEligible', updated_at = pg_catalog.clock_timestamp()
      FROM bandoora_private.notification_push_subscriptions AS s
      LEFT JOIN public.user_roles AS ur ON ur.user_id = s.user_id
     WHERE d.event_id = p_event_id AND d.installation_id = s.installation_id
       AND d.state IN ('PENDING', 'RETRY', 'PROCESSING')
       AND (d.state <> 'PROCESSING' OR d.lease_until <= pg_catalog.clock_timestamp())
       AND (NOT s.push_enabled
         OR (s.recipient_role = 'GUEST' AND s.user_id IS NOT NULL)
         OR (s.recipient_role = 'USER' AND (s.user_id IS NULL OR ur.role <> 'USER')));

    UPDATE bandoora_private.notification_deliveries AS d
       SET state = 'FAILED_REVIEW', claim_token = NULL, lease_until = NULL,
           last_error_code = 'RetryLimitReached', updated_at = pg_catalog.clock_timestamp()
     WHERE d.event_id = p_event_id AND d.state = 'RETRY' AND d.attempts >= 6;

    RETURN QUERY
    WITH candidates AS (
        SELECT d.event_id, d.installation_id
        FROM bandoora_private.notification_deliveries AS d
        JOIN bandoora_private.notification_push_subscriptions AS s
          ON s.installation_id = d.installation_id AND s.push_enabled
        LEFT JOIN public.user_roles AS ur ON ur.user_id = s.user_id
        WHERE d.event_id = p_event_id
          AND d.state IN ('PENDING', 'RETRY', 'PROCESSING')
          AND d.attempts < 6
          AND d.next_attempt_at <= pg_catalog.clock_timestamp()
          AND EXISTS (
              SELECT 1 FROM public.notification_events AS e
              JOIN public.destinations AS current_destination ON current_destination.id = e.destination_id
              WHERE e.id = d.event_id AND current_destination.publication_status = 'PUBLISHED'
          )
          AND (d.state <> 'PROCESSING' OR d.lease_until <= pg_catalog.clock_timestamp())
          AND (
            (s.recipient_role = 'GUEST' AND s.user_id IS NULL)
            OR (s.recipient_role = 'USER' AND s.user_id IS NOT NULL AND ur.role = 'USER')
          )
        ORDER BY d.next_attempt_at, d.installation_id
        FOR UPDATE OF d SKIP LOCKED
        LIMIT p_batch_size
    ), claimed AS (
        UPDATE bandoora_private.notification_deliveries AS d
           SET state = 'PROCESSING', attempts = d.attempts + 1,
               claim_token = pg_catalog.gen_random_uuid(),
               lease_until = pg_catalog.clock_timestamp() + interval '3 minutes',
               updated_at = pg_catalog.clock_timestamp()
          FROM candidates AS c
         WHERE d.event_id = c.event_id AND d.installation_id = c.installation_id
        RETURNING d.event_id, d.installation_id, d.claim_token, d.attempts
    )
    SELECT c.installation_id, s.fcm_token, s.user_id, s.recipient_role, c.claim_token, c.attempts
    FROM claimed AS c
    JOIN bandoora_private.notification_push_subscriptions AS s
      ON s.installation_id = c.installation_id;
END;
$function$;
ALTER FUNCTION public.claim_notification_delivery_targets(uuid, uuid, integer) OWNER TO postgres;
REVOKE ALL ON FUNCTION public.claim_notification_delivery_targets(uuid, uuid, integer)
    FROM PUBLIC, anon, authenticated, service_role;
GRANT EXECUTE ON FUNCTION public.claim_notification_delivery_targets(uuid, uuid, integer) TO service_role;

CREATE OR REPLACE FUNCTION public.finish_notification_delivery(
    p_event_id uuid,
    p_installation_id uuid,
    p_delivery_claim_token uuid,
    p_success boolean,
    p_error_code text DEFAULT NULL,
    p_fcm_message_name text DEFAULT NULL
)
RETURNS boolean
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = ''
AS $function$
DECLARE
    v_attempts smallint;
    v_delay_seconds integer;
    v_error_code text;
BEGIN
    SELECT d.attempts INTO v_attempts
    FROM bandoora_private.notification_deliveries AS d
    WHERE d.event_id = p_event_id AND d.installation_id = p_installation_id
      AND d.state = 'PROCESSING' AND d.claim_token = p_delivery_claim_token
    FOR UPDATE;
    IF NOT FOUND THEN RETURN false; END IF;
    IF p_success IS NULL THEN RAISE EXCEPTION 'Delivery result is required' USING ERRCODE = '22023'; END IF;

    IF p_success THEN
        UPDATE bandoora_private.notification_deliveries AS d
           SET state = 'SENT', sent_at = pg_catalog.clock_timestamp(),
               fcm_message_name = CASE WHEN p_fcm_message_name ~ '^projects/[A-Za-z0-9_-]+/messages/[A-Za-z0-9_-]+$'
                   THEN pg_catalog.left(p_fcm_message_name, 512) ELSE NULL END,
               claim_token = NULL, lease_until = NULL, last_error_code = NULL,
               updated_at = pg_catalog.clock_timestamp()
         WHERE d.event_id = p_event_id AND d.installation_id = p_installation_id;
        RETURN true;
    END IF;

    v_error_code := CASE WHEN p_error_code ~ '^[A-Za-z][A-Za-z0-9_]{0,63}$'
        THEN p_error_code ELSE 'FcmDeliveryFailure' END;
    IF v_error_code = 'UNREGISTERED' THEN
        UPDATE bandoora_private.notification_push_subscriptions AS s
           SET push_enabled = false, updated_at = pg_catalog.clock_timestamp()
         WHERE s.installation_id = p_installation_id;
        UPDATE bandoora_private.notification_deliveries AS d
           SET state = 'SUPPRESSED', claim_token = NULL, lease_until = NULL,
               last_error_code = 'TokenUnregistered', updated_at = pg_catalog.clock_timestamp()
         WHERE d.event_id = p_event_id AND d.installation_id = p_installation_id;
        RETURN true;
    END IF;

    IF v_attempts >= 6 THEN
        UPDATE bandoora_private.notification_deliveries AS d
           SET state = 'FAILED_REVIEW', claim_token = NULL, lease_until = NULL,
               last_error_code = v_error_code, updated_at = pg_catalog.clock_timestamp()
         WHERE d.event_id = p_event_id AND d.installation_id = p_installation_id;
    ELSE
        v_delay_seconds := LEAST(3600, 15 * pg_catalog.power(2, v_attempts - 1)::integer);
        UPDATE bandoora_private.notification_deliveries AS d
           SET state = 'RETRY', next_attempt_at = pg_catalog.clock_timestamp() + v_delay_seconds * interval '1 second',
               claim_token = NULL, lease_until = NULL, last_error_code = v_error_code,
               updated_at = pg_catalog.clock_timestamp()
         WHERE d.event_id = p_event_id AND d.installation_id = p_installation_id;
    END IF;
    RETURN true;
END;
$function$;
ALTER FUNCTION public.finish_notification_delivery(uuid, uuid, uuid, boolean, text, text) OWNER TO postgres;
REVOKE ALL ON FUNCTION public.finish_notification_delivery(uuid, uuid, uuid, boolean, text, text)
    FROM PUBLIC, anon, authenticated, service_role;
GRANT EXECUTE ON FUNCTION public.finish_notification_delivery(uuid, uuid, uuid, boolean, text, text) TO service_role;

CREATE OR REPLACE FUNCTION public.finish_notification_dispatch_job(
    p_event_id uuid,
    p_claim_token uuid
)
RETURNS text
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = ''
AS $function$
DECLARE
    v_state text;
    v_next_attempt timestamptz;
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM bandoora_private.notification_dispatch_jobs AS j
        WHERE j.event_id = p_event_id AND j.state = 'PROCESSING'
          AND j.claim_token = p_claim_token
    ) THEN RETURN 'STALE_CLAIM'; END IF;

    IF EXISTS (
        SELECT 1 FROM bandoora_private.notification_deliveries AS d
        WHERE d.event_id = p_event_id AND d.state IN ('PENDING', 'RETRY', 'PROCESSING')
    ) THEN
        SELECT pg_catalog.min(
            CASE WHEN d.state = 'PROCESSING'
                THEN COALESCE(d.lease_until, pg_catalog.clock_timestamp() + interval '1 minute')
                ELSE d.next_attempt_at
            END
        ) INTO v_next_attempt
        FROM bandoora_private.notification_deliveries AS d
        WHERE d.event_id = p_event_id AND d.state IN ('PENDING', 'RETRY', 'PROCESSING');
        UPDATE bandoora_private.notification_dispatch_jobs AS j
           SET state = 'RETRY', next_attempt_at = COALESCE(v_next_attempt, pg_catalog.clock_timestamp() + interval '1 minute'),
               claim_token = NULL, lease_until = NULL, completed_at = NULL
         WHERE j.event_id = p_event_id AND j.claim_token = p_claim_token;
        RETURN 'RETRY';
    END IF;

    IF EXISTS (
        SELECT 1 FROM bandoora_private.notification_deliveries AS d
        WHERE d.event_id = p_event_id AND d.state = 'FAILED_REVIEW'
    ) THEN
        v_state := 'FAILED_REVIEW';
    ELSE
        v_state := 'COMPLETE';
    END IF;
    UPDATE bandoora_private.notification_dispatch_jobs AS j
       SET state = v_state,
           completed_at = pg_catalog.clock_timestamp(),
           claim_token = NULL, lease_until = NULL
     WHERE j.event_id = p_event_id AND j.claim_token = p_claim_token;
    RETURN v_state;
END;
$function$;
ALTER FUNCTION public.finish_notification_dispatch_job(uuid, uuid) OWNER TO postgres;
REVOKE ALL ON FUNCTION public.finish_notification_dispatch_job(uuid, uuid)
    FROM PUBLIC, anon, authenticated, service_role;
GRANT EXECUTE ON FUNCTION public.finish_notification_dispatch_job(uuid, uuid) TO service_role;

COMMIT;
