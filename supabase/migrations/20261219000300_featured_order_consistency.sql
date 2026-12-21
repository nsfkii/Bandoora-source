-- Phase 4.2B: enforce a dense, contiguous 1..N featured rank set (N <= 5).
-- Hosted migration has not been applied. Production data repair is a separate,
-- fail-closed Admin RPC call after its exact read-only guard passes.
BEGIN;

DO $guard$
BEGIN
    IF to_regclass('public.destinations') IS NULL
       OR to_regclass('public.destinations_featured_order_unique_idx') IS NULL
       OR NOT EXISTS (
           SELECT 1 FROM pg_catalog.pg_index i
           WHERE i.indexrelid = 'public.destinations_featured_order_unique_idx'::regclass
             AND i.indisunique AND i.indisvalid AND i.indpred IS NOT NULL
       ) THEN
        RAISE EXCEPTION 'Featured order prerequisites are missing or invalid';
    END IF;
    IF NOT EXISTS (
        SELECT 1 FROM pg_catalog.pg_trigger t
        WHERE t.tgrelid='public.destinations'::regclass
          AND t.tgname='destinations_clear_featured_order_before_status'
          AND NOT t.tgisinternal AND t.tgenabled <> 'D'
    ) OR NOT EXISTS (
        SELECT 1 FROM pg_catalog.pg_trigger t
        WHERE t.tgrelid='public.destinations'::regclass
          AND t.tgname='destinations_set_updated_at'
          AND NOT t.tgisinternal AND t.tgenabled <> 'D'
    ) OR NOT EXISTS (
        SELECT 1 FROM pg_catalog.pg_trigger t
        WHERE t.tgrelid='public.destinations'::regclass
          AND t.tgname='destinations_admin_audit'
          AND NOT t.tgisinternal AND t.tgenabled <> 'D'
    ) THEN
        RAISE EXCEPTION 'Required status, updated_at, or Admin audit trigger is missing or disabled';
    END IF;
    IF has_column_privilege('authenticated','public.destinations','featured_order','UPDATE') THEN
        RAISE EXCEPTION 'Direct authenticated featured-order writes are still granted';
    END IF;
    IF (SELECT count(*) FROM public.destinations WHERE featured_order IS NOT NULL) > 5
       OR EXISTS (SELECT 1 FROM public.destinations
                  WHERE featured_order IS NOT NULL
                    AND (featured_order <= 0 OR publication_status <> 'PUBLISHED')) THEN
        RAISE EXCEPTION 'Featured membership violates the approved five-member schema';
    END IF;
END;
$guard$;

CREATE OR REPLACE FUNCTION bandoora_private.compact_featured_destination_orders()
RETURNS integer
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = ''
AS $function$
DECLARE
    v_ids uuid[];
    v_orders smallint[];
    v_scratch_orders smallint[] := ARRAY[]::smallint[];
    v_scratch_order smallint;
    v_count integer;
    v_index integer;
BEGIN
    -- Shared with membership and reorder RPCs. Acquire before destination row locks.
    PERFORM pg_catalog.pg_advisory_xact_lock(81002408102::bigint);
    PERFORM d.id
      FROM public.destinations AS d
     WHERE d.featured_order IS NOT NULL
     ORDER BY d.id
     FOR UPDATE;

    SELECT count(*)::integer INTO v_count
      FROM public.destinations AS d
     WHERE d.featured_order IS NOT NULL;
    IF v_count > 5 OR EXISTS (
        SELECT 1 FROM public.destinations AS d
         WHERE d.featured_order IS NOT NULL
           AND (d.featured_order <= 0 OR d.publication_status <> 'PUBLISHED')
    ) THEN
        RAISE EXCEPTION 'Featured order set is outside the approved invariant' USING ERRCODE = '23514';
    END IF;
    IF v_count = 0 THEN RETURN 0; END IF;

    SELECT pg_catalog.array_agg(d.id ORDER BY d.featured_order, d.id),
           pg_catalog.array_agg(d.featured_order ORDER BY d.featured_order, d.id)
      INTO v_ids, v_orders
      FROM public.destinations AS d
     WHERE d.featured_order IS NOT NULL;
    IF v_orders = ARRAY(
        SELECT n::smallint FROM pg_catalog.generate_series(1, v_count) AS g(n)
    ) THEN
        RETURN 0;
    END IF;

    -- Move each non-NULL value to a free positive scratch value above the final
    -- range. The partial unique index remains valid at every statement boundary;
    -- no member passes through NULL during compaction.
    FOR v_index IN 1..v_count LOOP
        SELECT g.n::smallint INTO v_scratch_order
          FROM pg_catalog.generate_series(v_count + 1, 32767) AS g(n)
         WHERE NOT (g.n::smallint = ANY(v_scratch_orders))
           AND NOT EXISTS (
               SELECT 1 FROM public.destinations AS d WHERE d.featured_order = g.n::smallint
           )
         ORDER BY g.n
         LIMIT 1;
        IF v_scratch_order IS NULL THEN
            RAISE EXCEPTION 'No safe featured-order scratch value is available' USING ERRCODE = '23514';
        END IF;
        UPDATE public.destinations AS d
           SET featured_order = v_scratch_order
         WHERE d.id = v_ids[v_index] AND d.featured_order IS NOT NULL;
        IF NOT FOUND THEN
            RAISE EXCEPTION 'Featured membership changed during compaction' USING ERRCODE = '40001';
        END IF;
        v_scratch_orders := pg_catalog.array_append(v_scratch_orders, v_scratch_order);
    END LOOP;

    FOR v_index IN 1..v_count LOOP
        UPDATE public.destinations AS d
           SET featured_order = v_index::smallint
         WHERE d.id = v_ids[v_index] AND d.featured_order = v_scratch_orders[v_index];
        IF NOT FOUND THEN
            RAISE EXCEPTION 'Featured order finalization failed' USING ERRCODE = '40001';
        END IF;
    END LOOP;
    RETURN v_count;
END;
$function$;
ALTER FUNCTION bandoora_private.compact_featured_destination_orders() OWNER TO postgres;
REVOKE ALL ON FUNCTION bandoora_private.compact_featured_destination_orders()
    FROM PUBLIC, anon, authenticated, service_role;

CREATE OR REPLACE FUNCTION bandoora_private.lock_featured_order_mutations()
RETURNS trigger
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = ''
AS $function$
BEGIN
    -- A statement trigger runs before row updates acquire their row locks, keeping
    -- direct Admin publication changes in the same lock order as the RPCs.
    PERFORM pg_catalog.pg_advisory_xact_lock(81002408102::bigint);
    RETURN NULL;
END;
$function$;
ALTER FUNCTION bandoora_private.lock_featured_order_mutations() OWNER TO postgres;
REVOKE ALL ON FUNCTION bandoora_private.lock_featured_order_mutations()
    FROM PUBLIC, anon, authenticated, service_role;

CREATE OR REPLACE FUNCTION bandoora_private.compact_after_publication_change()
RETURNS trigger
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = ''
AS $function$
BEGIN
    PERFORM bandoora_private.compact_featured_destination_orders();
    RETURN NULL;
END;
$function$;
ALTER FUNCTION bandoora_private.compact_after_publication_change() OWNER TO postgres;
REVOKE ALL ON FUNCTION bandoora_private.compact_after_publication_change()
    FROM PUBLIC, anon, authenticated, service_role;

DROP TRIGGER IF EXISTS destinations_featured_order_lock_status ON public.destinations;
CREATE TRIGGER destinations_featured_order_lock_status
    BEFORE UPDATE OF publication_status ON public.destinations
    FOR EACH STATEMENT EXECUTE FUNCTION bandoora_private.lock_featured_order_mutations();
DROP TRIGGER IF EXISTS destinations_compact_after_publication_change ON public.destinations;
CREATE TRIGGER destinations_compact_after_publication_change
    AFTER UPDATE OF publication_status ON public.destinations
    FOR EACH STATEMENT EXECUTE FUNCTION bandoora_private.compact_after_publication_change();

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
    PERFORM pg_catalog.pg_advisory_xact_lock(81002408102::bigint);
    SELECT d.publication_status, d.featured_order, d.updated_at
      INTO v_status, v_current_order, v_updated_at
      FROM public.destinations AS d WHERE d.id = p_destination_id FOR UPDATE;
    IF NOT FOUND THEN RETURN pg_catalog.jsonb_build_object('state', 'MISSING'); END IF;

    IF (p_featured AND v_current_order IS NOT NULL) OR (NOT p_featured AND v_current_order IS NULL) THEN
        RETURN pg_catalog.jsonb_build_object('state', 'ALREADY_SET', 'featured_order', v_current_order);
    END IF;
    IF v_updated_at IS DISTINCT FROM p_expected_updated_at THEN
        RETURN pg_catalog.jsonb_build_object('state', 'CONFLICT', 'featured_order', v_current_order);
    END IF;

    IF NOT p_featured THEN
        UPDATE public.destinations AS d SET featured_order = NULL WHERE d.id = p_destination_id;
        PERFORM bandoora_private.compact_featured_destination_orders();
        RETURN pg_catalog.jsonb_build_object('state', 'COMMITTED', 'featured_order', NULL);
    END IF;
    IF v_status IS DISTINCT FROM 'PUBLISHED' THEN
        RETURN pg_catalog.jsonb_build_object('state', 'NOT_PUBLISHED');
    END IF;

    SELECT count(*)::integer INTO v_featured_count
      FROM public.destinations AS d WHERE d.featured_order IS NOT NULL;
    IF v_featured_count >= 5 THEN
        RETURN pg_catalog.jsonb_build_object('state', 'LIMIT_REACHED', 'maximum', 5);
    END IF;

    -- Normalize any pre-existing sparse set before appending. This preserves its
    -- relative order and makes a legitimate addition the single NULL->1..N event.
    PERFORM bandoora_private.compact_featured_destination_orders();
    SELECT count(*)::integer + 1 INTO v_next_order
      FROM public.destinations AS d WHERE d.featured_order IS NOT NULL;
    IF v_next_order > 5 THEN
        RAISE EXCEPTION 'Featured capacity changed during serialized append' USING ERRCODE = '40001';
    END IF;
    UPDATE public.destinations AS d
       SET featured_order = v_next_order::smallint
     WHERE d.id = p_destination_id;
    RETURN pg_catalog.jsonb_build_object('state', 'COMMITTED', 'featured_order', v_next_order);
END;
$function$;
ALTER FUNCTION public.set_destination_featured(uuid, timestamptz, boolean) OWNER TO postgres;
REVOKE ALL ON FUNCTION public.set_destination_featured(uuid, timestamptz, boolean)
    FROM PUBLIC, anon, authenticated, service_role;
GRANT EXECUTE ON FUNCTION public.set_destination_featured(uuid, timestamptz, boolean) TO authenticated;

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
    v_scratch_order smallint;
    v_new_destination_order smallint;
    v_new_neighbor_order smallint;
BEGIN
    IF p_destination_id IS NULL OR p_expected_destination_updated_at IS NULL
       OR p_expected_destination_order IS NULL OR p_expected_neighbor_id IS NULL
       OR p_expected_neighbor_updated_at IS NULL OR p_expected_neighbor_order IS NULL
       OR p_direction IS NULL OR p_direction NOT IN ('UP', 'DOWN')
       OR p_destination_id = p_expected_neighbor_id
       OR p_expected_destination_order <= 0 OR p_expected_neighbor_order <= 0 THEN
        RAISE EXCEPTION 'Required featured ordering identity is invalid' USING ERRCODE = '22023';
    END IF;

    PERFORM pg_catalog.pg_advisory_xact_lock(81002408102::bigint);
    PERFORM d.id FROM public.destinations AS d
     WHERE d.publication_status = 'PUBLISHED' AND d.featured_order IS NOT NULL
     ORDER BY d.id FOR UPDATE;
    SELECT d.publication_status, d.featured_order, d.updated_at
      INTO v_status, v_destination_order, v_destination_updated_at
      FROM public.destinations AS d WHERE d.id = p_destination_id;
    IF NOT FOUND THEN RETURN pg_catalog.jsonb_build_object('state', 'MISSING'); END IF;
    IF v_status IS DISTINCT FROM 'PUBLISHED' THEN RETURN pg_catalog.jsonb_build_object('state', 'NOT_PUBLISHED'); END IF;
    IF v_destination_order IS NULL THEN RETURN pg_catalog.jsonb_build_object('state', 'NOT_FEATURED'); END IF;
    IF v_destination_order IS DISTINCT FROM p_expected_destination_order
       OR v_destination_updated_at IS DISTINCT FROM p_expected_destination_updated_at THEN
        RETURN pg_catalog.jsonb_build_object('state', 'CONFLICT');
    END IF;

    IF p_direction = 'UP' THEN
        SELECT d.id, d.featured_order, d.updated_at
          INTO v_neighbor_id, v_neighbor_order, v_neighbor_updated_at
          FROM public.destinations AS d
         WHERE d.publication_status = 'PUBLISHED' AND d.featured_order < v_destination_order
         ORDER BY d.featured_order DESC, d.id LIMIT 1;
    ELSE
        SELECT d.id, d.featured_order, d.updated_at
          INTO v_neighbor_id, v_neighbor_order, v_neighbor_updated_at
          FROM public.destinations AS d
         WHERE d.publication_status = 'PUBLISHED' AND d.featured_order > v_destination_order
         ORDER BY d.featured_order, d.id LIMIT 1;
    END IF;
    IF NOT FOUND THEN RETURN pg_catalog.jsonb_build_object('state', 'EDGE'); END IF;
    IF v_neighbor_id IS DISTINCT FROM p_expected_neighbor_id
       OR v_neighbor_order IS DISTINCT FROM p_expected_neighbor_order
       OR v_neighbor_updated_at IS DISTINCT FROM p_expected_neighbor_updated_at THEN
        RETURN pg_catalog.jsonb_build_object('state', 'CONFLICT');
    END IF;

    SELECT g.n::smallint INTO v_scratch_order
      FROM pg_catalog.generate_series(1, 32767) AS g(n)
     WHERE NOT EXISTS (SELECT 1 FROM public.destinations AS d WHERE d.featured_order = g.n::smallint)
     ORDER BY g.n LIMIT 1;
    IF v_scratch_order IS NULL THEN
        RAISE EXCEPTION 'No safe featured-order swap value is available' USING ERRCODE = '23514';
    END IF;
    UPDATE public.destinations AS d SET featured_order = v_scratch_order WHERE d.id = p_destination_id;
    UPDATE public.destinations AS d SET featured_order = v_destination_order WHERE d.id = v_neighbor_id;
    UPDATE public.destinations AS d SET featured_order = v_neighbor_order WHERE d.id = p_destination_id;
    PERFORM bandoora_private.compact_featured_destination_orders();

    SELECT d.featured_order INTO v_new_destination_order FROM public.destinations AS d WHERE d.id=p_destination_id;
    SELECT d.featured_order INTO v_new_neighbor_order FROM public.destinations AS d WHERE d.id=v_neighbor_id;
    RETURN pg_catalog.jsonb_build_object('state', 'COMMITTED',
        'destination_id', p_destination_id, 'neighbor_id', v_neighbor_id,
        'destination_order', v_new_destination_order, 'neighbor_order', v_new_neighbor_order);
END;
$function$;
ALTER FUNCTION public.move_destination_featured(uuid, timestamptz, smallint, uuid, timestamptz, smallint, text) OWNER TO postgres;
REVOKE ALL ON FUNCTION public.move_destination_featured(uuid, timestamptz, smallint, uuid, timestamptz, smallint, text)
    FROM PUBLIC, anon, authenticated, service_role;
GRANT EXECUTE ON FUNCTION public.move_destination_featured(uuid, timestamptz, smallint, uuid, timestamptz, smallint, text)
    TO authenticated;

CREATE OR REPLACE FUNCTION public.repair_featured_order_gaps(
    p_expected_ids uuid[],
    p_expected_orders smallint[],
    p_expected_updated_at timestamptz[]
)
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = ''
AS $function$
DECLARE
    v_actor uuid := bandoora_private.media_assert_admin();
    v_ids uuid[];
    v_orders smallint[];
    v_updated_at timestamptz[];
    v_count integer;
    v_compacted integer;
BEGIN
    IF p_expected_ids IS NULL OR p_expected_orders IS NULL OR p_expected_updated_at IS NULL
       OR pg_catalog.cardinality(p_expected_ids) NOT BETWEEN 1 AND 5
       OR pg_catalog.cardinality(p_expected_ids) <> pg_catalog.cardinality(p_expected_orders)
       OR pg_catalog.cardinality(p_expected_ids) <> pg_catalog.cardinality(p_expected_updated_at)
       OR EXISTS (SELECT 1 FROM pg_catalog.unnest(p_expected_ids) AS x(id) WHERE x.id IS NULL)
       OR EXISTS (SELECT 1 FROM pg_catalog.unnest(p_expected_orders) AS x(ord) WHERE x.ord IS NULL)
       OR EXISTS (SELECT 1 FROM pg_catalog.unnest(p_expected_updated_at) AS x(ts) WHERE x.ts IS NULL)
       OR (SELECT pg_catalog.count(DISTINCT id) FROM pg_catalog.unnest(p_expected_ids) AS x(id))
            <> pg_catalog.cardinality(p_expected_ids) THEN
        RAISE EXCEPTION 'Expected featured repair snapshot is invalid' USING ERRCODE = '22023';
    END IF;

    PERFORM pg_catalog.pg_advisory_xact_lock(81002408102::bigint);
    PERFORM d.id FROM public.destinations AS d WHERE d.featured_order IS NOT NULL ORDER BY d.id FOR UPDATE;
    SELECT pg_catalog.array_agg(d.id ORDER BY d.featured_order, d.id),
           pg_catalog.array_agg(d.featured_order ORDER BY d.featured_order, d.id),
           pg_catalog.array_agg(d.updated_at ORDER BY d.featured_order, d.id),
           pg_catalog.count(*)::integer
      INTO v_ids, v_orders, v_updated_at, v_count
      FROM public.destinations AS d WHERE d.featured_order IS NOT NULL;
    IF v_count > 5 THEN RAISE EXCEPTION 'Featured capacity invariant is violated' USING ERRCODE = '23514'; END IF;
    IF v_ids IS DISTINCT FROM p_expected_ids OR v_orders IS DISTINCT FROM p_expected_orders
       OR v_updated_at IS DISTINCT FROM p_expected_updated_at THEN
        RETURN pg_catalog.jsonb_build_object('state', 'CONFLICT');
    END IF;

    v_compacted := bandoora_private.compact_featured_destination_orders();
    SELECT pg_catalog.array_agg(d.featured_order ORDER BY d.featured_order, d.id)
      INTO v_orders FROM public.destinations AS d WHERE d.featured_order IS NOT NULL;
    IF v_orders IS DISTINCT FROM ARRAY(
        SELECT n::smallint FROM pg_catalog.generate_series(1, v_count) AS g(n)
    ) THEN
        RAISE EXCEPTION 'Featured order repair did not produce a contiguous sequence' USING ERRCODE = '23514';
    END IF;
    RETURN pg_catalog.jsonb_build_object('state', CASE WHEN v_compacted=0 THEN 'ALREADY_DENSE' ELSE 'COMMITTED' END,
        'member_count', v_count, 'compacted_rows', v_compacted);
END;
$function$;
ALTER FUNCTION public.repair_featured_order_gaps(uuid[], smallint[], timestamptz[]) OWNER TO postgres;
REVOKE ALL ON FUNCTION public.repair_featured_order_gaps(uuid[], smallint[], timestamptz[])
    FROM PUBLIC, anon, authenticated, service_role;
GRANT EXECUTE ON FUNCTION public.repair_featured_order_gaps(uuid[], smallint[], timestamptz[]) TO authenticated;

COMMIT;
