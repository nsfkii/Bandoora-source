-- Phase 2.8.2: transactional move-up/down between adjacent featured rows.
-- A free positive scratch order avoids violating the existing immediate unique index.
BEGIN;

CREATE OR REPLACE FUNCTION public.move_destination_featured(
    p_destination_id uuid,
    p_expected_destination_updated_at timestamptz,
    p_expected_destination_order smallint,
    p_expected_neighbor_id uuid,
    p_expected_neighbor_updated_at timestamptz,
    p_expected_neighbor_order smallint,
    p_direction text
)
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = ''
AS $function$
DECLARE
    v_actor uuid := bandoora_private.media_assert_admin();
    v_status text;
    v_destination_order smallint;
    v_destination_updated_at timestamptz;
    v_neighbor_id uuid;
    v_neighbor_order smallint;
    v_neighbor_updated_at timestamptz;
    v_actual_neighbor_id uuid;
    v_scratch_order smallint;
BEGIN
    IF p_destination_id IS NULL OR p_expected_destination_updated_at IS NULL
       OR p_expected_destination_order IS NULL OR p_expected_neighbor_id IS NULL
       OR p_expected_neighbor_updated_at IS NULL OR p_expected_neighbor_order IS NULL
       OR p_direction IS NULL OR p_direction NOT IN ('UP', 'DOWN')
       OR p_destination_id = p_expected_neighbor_id
       OR p_expected_destination_order <= 0 OR p_expected_neighbor_order <= 0 THEN
        RAISE EXCEPTION 'Required featured ordering identity is invalid' USING ERRCODE = '22023';
    END IF;

    -- Use the same serialization lock as membership changes, then lock the
    -- complete featured set in stable UUID order. Other Admin RPCs take this
    -- advisory lock before any destination-row lock, avoiding lock inversion.
    PERFORM pg_catalog.pg_advisory_xact_lock(81002408102::bigint);
    PERFORM d.id
      FROM public.destinations AS d
     WHERE d.publication_status = 'PUBLISHED' AND d.featured_order IS NOT NULL
     ORDER BY d.id
     FOR UPDATE;

    SELECT d.publication_status, d.featured_order, d.updated_at
      INTO v_status, v_destination_order, v_destination_updated_at
      FROM public.destinations AS d
     WHERE d.id = p_destination_id;
    IF NOT FOUND THEN
        RETURN pg_catalog.jsonb_build_object('state', 'MISSING');
    END IF;
    IF v_status IS DISTINCT FROM 'PUBLISHED' THEN
        RETURN pg_catalog.jsonb_build_object('state', 'NOT_PUBLISHED');
    END IF;
    IF v_destination_order IS NULL THEN
        RETURN pg_catalog.jsonb_build_object('state', 'NOT_FEATURED');
    END IF;
    IF v_destination_order IS DISTINCT FROM p_expected_destination_order
       OR v_destination_updated_at IS DISTINCT FROM p_expected_destination_updated_at THEN
        RETURN pg_catalog.jsonb_build_object('state', 'CONFLICT');
    END IF;

    IF p_direction = 'UP' THEN
        SELECT d.id, d.featured_order, d.updated_at
          INTO v_neighbor_id, v_neighbor_order, v_neighbor_updated_at
          FROM public.destinations AS d
         WHERE d.publication_status = 'PUBLISHED' AND d.featured_order < v_destination_order
         ORDER BY d.featured_order DESC, d.id
         LIMIT 1;
    ELSE
        SELECT d.id, d.featured_order, d.updated_at
          INTO v_neighbor_id, v_neighbor_order, v_neighbor_updated_at
          FROM public.destinations AS d
         WHERE d.publication_status = 'PUBLISHED' AND d.featured_order > v_destination_order
         ORDER BY d.featured_order, d.id
         LIMIT 1;
    END IF;
    IF NOT FOUND THEN
        RETURN pg_catalog.jsonb_build_object('state', 'EDGE');
    END IF;

    IF v_neighbor_id IS DISTINCT FROM p_expected_neighbor_id
       OR v_neighbor_order IS DISTINCT FROM p_expected_neighbor_order
       OR v_neighbor_updated_at IS DISTINCT FROM p_expected_neighbor_updated_at THEN
        RETURN pg_catalog.jsonb_build_object('state', 'CONFLICT');
    END IF;

    -- A positive unused value always exists because at most five rows are
    -- featured and the order column is a positive smallint. Three audited row
    -- updates perform the swap safely under the immediate partial unique index.
    SELECT s.order_value::smallint
      INTO v_scratch_order
      FROM pg_catalog.generate_series(1, 32767) AS s(order_value)
     WHERE NOT EXISTS (
         SELECT 1 FROM public.destinations AS d WHERE d.featured_order = s.order_value
     )
     ORDER BY s.order_value
     LIMIT 1;
    IF v_scratch_order IS NULL THEN
        RETURN pg_catalog.jsonb_build_object('state', 'ORDER_EXHAUSTED');
    END IF;

    UPDATE public.destinations AS d SET featured_order = v_scratch_order WHERE d.id = p_destination_id;
    UPDATE public.destinations AS d SET featured_order = v_destination_order WHERE d.id = v_neighbor_id;
    UPDATE public.destinations AS d SET featured_order = v_neighbor_order WHERE d.id = p_destination_id;

    RETURN pg_catalog.jsonb_build_object(
        'state', 'COMMITTED',
        'destination_id', p_destination_id,
        'neighbor_id', v_neighbor_id,
        'destination_order', v_neighbor_order,
        'neighbor_order', v_destination_order
    );
END;
$function$;

ALTER FUNCTION public.move_destination_featured(uuid, timestamptz, smallint, uuid, timestamptz, smallint, text) OWNER TO postgres;
REVOKE ALL ON FUNCTION public.move_destination_featured(uuid, timestamptz, smallint, uuid, timestamptz, smallint, text)
    FROM PUBLIC, anon, authenticated, service_role;
GRANT EXECUTE ON FUNCTION public.move_destination_featured(uuid, timestamptz, smallint, uuid, timestamptz, smallint, text)
    TO authenticated;

COMMIT;
