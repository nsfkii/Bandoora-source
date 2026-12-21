-- Phase 4.2B corrective migration: accept canonical FCM HTTP v1 message IDs.
-- PREPARED LOCALLY ONLY. Do not apply without separate operator approval.
-- This changes only persistence validation; delivery state, retries, grants, and data remain unchanged.
BEGIN;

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
               fcm_message_name = CASE
                   WHEN p_fcm_message_name IS NOT NULL
                    AND pg_catalog.length(p_fcm_message_name) <= 512 THEN
                       CASE WHEN p_fcm_message_name ~ '^projects/[A-Za-z0-9_-]{1,128}/messages/[A-Za-z0-9]([A-Za-z0-9._~:-]|%[A-Fa-f0-9]{2})*$'
                            THEN p_fcm_message_name ELSE NULL END
                   ELSE NULL END,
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

COMMIT;
