-- Phase 2.8.1.1: expand serialized featured membership from two to five.
-- Incremental only: preserves the existing RPC security contract and all current rows.
BEGIN;

CREATE OR REPLACE FUNCTION public.set_destination_featured(
    p_destination_id uuid,
    p_expected_updated_at timestamptz,
    p_featured boolean
)
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = ''
AS $function$
DECLARE
    v_actor uuid := bandoora_private.media_assert_admin();
    v_status text;
    v_current_order smallint;
    v_updated_at timestamptz;
    v_featured_count integer;
    v_next_order integer;
BEGIN
    IF p_destination_id IS NULL OR p_expected_updated_at IS NULL OR p_featured IS NULL THEN
        RAISE EXCEPTION 'Required featured membership identity is missing' USING ERRCODE = '22023';
    END IF;

    -- Keep the existing global serialization lock before the target row lock.
    PERFORM pg_catalog.pg_advisory_xact_lock(81002408102::bigint);
    SELECT d.publication_status, d.featured_order, d.updated_at
      INTO v_status, v_current_order, v_updated_at
      FROM public.destinations AS d
     WHERE d.id = p_destination_id
     FOR UPDATE;
    IF NOT FOUND THEN
        RETURN pg_catalog.jsonb_build_object('state', 'MISSING');
    END IF;

    IF (p_featured AND v_current_order IS NOT NULL) OR (NOT p_featured AND v_current_order IS NULL) THEN
        RETURN pg_catalog.jsonb_build_object('state', 'ALREADY_SET', 'featured_order', v_current_order);
    END IF;
    IF v_updated_at IS DISTINCT FROM p_expected_updated_at THEN
        RETURN pg_catalog.jsonb_build_object('state', 'CONFLICT', 'featured_order', v_current_order);
    END IF;
    IF NOT p_featured THEN
        UPDATE public.destinations AS d SET featured_order = NULL WHERE d.id = p_destination_id;
        RETURN pg_catalog.jsonb_build_object('state', 'COMMITTED', 'featured_order', NULL);
    END IF;
    IF v_status IS DISTINCT FROM 'PUBLISHED' THEN
        RETURN pg_catalog.jsonb_build_object('state', 'NOT_PUBLISHED');
    END IF;

    SELECT count(*) INTO v_featured_count
      FROM public.destinations AS d
     WHERE d.publication_status = 'PUBLISHED' AND d.featured_order IS NOT NULL;
    IF v_featured_count >= 5 THEN
        RETURN pg_catalog.jsonb_build_object('state', 'LIMIT_REACHED', 'maximum', 5);
    END IF;

    SELECT COALESCE(max(d.featured_order), 0) + 1 INTO v_next_order
      FROM public.destinations AS d
     WHERE d.publication_status = 'PUBLISHED' AND d.featured_order IS NOT NULL;
    IF v_next_order > 32767 THEN
        RETURN pg_catalog.jsonb_build_object('state', 'ORDER_EXHAUSTED');
    END IF;
    UPDATE public.destinations AS d SET featured_order = v_next_order::smallint WHERE d.id = p_destination_id;
    RETURN pg_catalog.jsonb_build_object('state', 'COMMITTED', 'featured_order', v_next_order);
END;
$function$;

ALTER FUNCTION public.set_destination_featured(uuid, timestamptz, boolean) OWNER TO postgres;
REVOKE ALL ON FUNCTION public.set_destination_featured(uuid, timestamptz, boolean)
    FROM PUBLIC, anon, authenticated, service_role;
GRANT EXECUTE ON FUNCTION public.set_destination_featured(uuid, timestamptz, boolean) TO authenticated;

COMMIT;
