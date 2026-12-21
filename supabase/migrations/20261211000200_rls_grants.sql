-- Bandoora Phase 2.0.4A revision: least-privilege grants and RLS.
-- NOT EXECUTED. External review and explicit user approval are required first.
-- Run as postgres only after the deployed 2.0.3 schema has been re-verified.

BEGIN;

REVOKE ALL PRIVILEGES ON TABLE
    public.profiles, public.user_roles, public.regions, public.categories,
    public.destinations, public.destination_images, public.favorites,
    public.admin_activity_logs
FROM PUBLIC, anon, authenticated, service_role;

GRANT USAGE ON SCHEMA public TO anon, authenticated;
REVOKE CREATE ON SCHEMA public FROM PUBLIC, anon, authenticated, service_role;
REVOKE ALL PRIVILEGES ON SCHEMA bandoora_private FROM PUBLIC, anon, authenticated, service_role;

-- Keep future table defaults scoped to Bandoora's exposed public schema.
-- Do NOT globally alter PostgreSQL's function EXECUTE defaults: that would affect
-- postgres-created functions in unrelated Supabase/extension schemas. Per-schema
-- REVOKE cannot cancel built-in global PUBLIC EXECUTE (see README). Every function
-- created here is explicitly revoked in this transaction; future migrations must
-- do the same immediately after CREATE and before COMMIT.
-- The deployed initial migration only used schema-scoped defaults. Do not add a
-- global ALTER DEFAULT PRIVILEGES change here. Bandoora functions below are
-- individually revoked in this same transaction before commit.
ALTER DEFAULT PRIVILEGES FOR ROLE postgres IN SCHEMA public
    REVOKE ALL PRIVILEGES ON TABLES FROM PUBLIC, anon, authenticated, service_role;
ALTER DEFAULT PRIVILEGES FOR ROLE postgres IN SCHEMA public
    REVOKE EXECUTE ON FUNCTIONS FROM PUBLIC, anon, authenticated, service_role;

-- Narrow USER-only delete RPC: RLS SELECT remains limited to favorites of currently
-- published destinations. This function lets a USER remove only their own hidden
-- favorite without exposing the destination row or granting direct DELETE.
CREATE OR REPLACE FUNCTION public.delete_own_favorite(p_destination_id uuid)
RETURNS boolean
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = ''
AS $function$
DECLARE
    v_actor uuid := auth.uid();
    v_deleted integer;
BEGIN
    IF v_actor IS NULL OR NOT EXISTS (
        SELECT 1 FROM public.user_roles AS ur
        WHERE ur.user_id = v_actor AND ur.role = 'USER'
    ) THEN
        RAISE EXCEPTION 'USER session required';
    END IF;
    IF p_destination_id IS NULL THEN
        RAISE EXCEPTION 'Destination id is required';
    END IF;

    DELETE FROM public.favorites AS f
    WHERE f.user_id = v_actor AND f.destination_id = p_destination_id;
    GET DIAGNOSTICS v_deleted = ROW_COUNT;
    RETURN v_deleted = 1;
END;
$function$;
ALTER FUNCTION public.delete_own_favorite(uuid) OWNER TO postgres;
REVOKE ALL PRIVILEGES ON FUNCTION public.delete_own_favorite(uuid)
    FROM PUBLIC, anon, authenticated, service_role;
GRANT EXECUTE ON FUNCTION public.delete_own_favorite(uuid) TO authenticated;

-- The trigger writer derives API actors solely from auth.uid(). The sole maintenance
-- exception is a direct database session whose SESSION_USER is postgres; it records
-- a null actor plus a maintenance context. Data API requests cannot set this identity
-- via request JSON or a client-controlled flag. SQL Editor session identity must be
-- verified before relying on that maintenance path.
CREATE OR REPLACE FUNCTION bandoora_private.log_admin_content_change()
RETURNS trigger
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = ''
AS $function$
DECLARE
    v_actor uuid := auth.uid();
    v_is_maintenance boolean := false;
    v_row jsonb;
    v_entity_type text;
    v_entity_id text;
    v_entity_name text;
BEGIN
    IF v_actor IS NULL THEN
        v_is_maintenance := (SESSION_USER = 'postgres');
    ELSE
        IF NOT EXISTS (
            SELECT 1 FROM public.user_roles AS ur
            WHERE ur.user_id = v_actor AND ur.role = 'ADMIN'
        ) THEN
            RAISE EXCEPTION 'Trusted Admin context required for content audit';
        END IF;
    END IF;
    IF v_actor IS NULL AND NOT v_is_maintenance THEN
        RAISE EXCEPTION 'Trusted Admin or direct postgres maintenance context required';
    END IF;

    v_row := CASE WHEN TG_OP = 'DELETE' THEN pg_catalog.to_jsonb(OLD) ELSE pg_catalog.to_jsonb(NEW) END;
    v_entity_type := CASE TG_TABLE_NAME
        WHEN 'destinations' THEN 'destination'
        WHEN 'destination_images' THEN 'destination_image'
        WHEN 'regions' THEN 'region'
        WHEN 'categories' THEN 'category'
        ELSE NULL
    END;
    v_entity_id := CASE TG_TABLE_NAME
        WHEN 'destinations' THEN v_row ->> 'id'
        WHEN 'destination_images' THEN v_row ->> 'id'
        WHEN 'regions' THEN v_row ->> 'code'
        WHEN 'categories' THEN v_row ->> 'code'
        ELSE NULL
    END;
    v_entity_name := CASE TG_TABLE_NAME
        WHEN 'destinations' THEN v_row ->> 'name'
        WHEN 'regions' THEN v_row ->> 'name'
        WHEN 'categories' THEN v_row ->> 'name'
        WHEN 'destination_images' THEN (
            SELECT d.name FROM public.destinations AS d
            WHERE d.id = (v_row ->> 'destination_id')::uuid
        )
        ELSE NULL
    END;
    IF v_entity_type IS NULL OR v_entity_id IS NULL THEN
        RAISE EXCEPTION 'Unsupported or incomplete audited entity';
    END IF;

    -- One log row per affected row. action_type is lowercase INSERT/UPDATE/DELETE;
    -- entity_type is one of the four supported singular table names. The deployed
    -- schema accepts nonempty text and requires actor_role_snapshot='ADMIN'.
    INSERT INTO public.admin_activity_logs (
        actor_user_id, actor_role_snapshot, action_type, entity_type,
        entity_id, entity_name_snapshot, metadata
    ) VALUES (
        v_actor, 'ADMIN', pg_catalog.lower(TG_OP), v_entity_type,
        v_entity_id, v_entity_name,
        pg_catalog.jsonb_build_object(
            'table', TG_TABLE_NAME,
            'execution_context', CASE WHEN v_is_maintenance THEN 'database_maintenance' ELSE 'admin_api' END
        )
    );

    IF TG_OP = 'DELETE' THEN RETURN OLD; END IF;
    RETURN NEW;
END;
$function$;
ALTER FUNCTION bandoora_private.log_admin_content_change() OWNER TO postgres;
REVOKE ALL PRIVILEGES ON FUNCTION bandoora_private.log_admin_content_change()
    FROM PUBLIC, anon, authenticated, service_role;

DROP TRIGGER IF EXISTS destinations_admin_audit ON public.destinations;
CREATE TRIGGER destinations_admin_audit AFTER INSERT OR UPDATE OR DELETE ON public.destinations
    FOR EACH ROW EXECUTE FUNCTION bandoora_private.log_admin_content_change();
DROP TRIGGER IF EXISTS destination_images_admin_audit ON public.destination_images;
CREATE TRIGGER destination_images_admin_audit AFTER INSERT OR UPDATE OR DELETE ON public.destination_images
    FOR EACH ROW EXECUTE FUNCTION bandoora_private.log_admin_content_change();
DROP TRIGGER IF EXISTS regions_admin_media_audit ON public.regions;
CREATE TRIGGER regions_admin_media_audit AFTER UPDATE OF image_storage_path ON public.regions
    FOR EACH ROW EXECUTE FUNCTION bandoora_private.log_admin_content_change();
DROP TRIGGER IF EXISTS categories_admin_media_audit ON public.categories;
CREATE TRIGGER categories_admin_media_audit AFTER UPDATE OF image_storage_path ON public.categories
    FOR EACH ROW EXECUTE FUNCTION bandoora_private.log_admin_content_change();

GRANT SELECT ON TABLE public.regions, public.categories, public.destinations,
    public.destination_images TO anon, authenticated;
GRANT SELECT (user_id, display_name, created_at, updated_at) ON public.profiles TO authenticated;
GRANT UPDATE (display_name) ON public.profiles TO authenticated;
GRANT SELECT (user_id, role) ON public.user_roles TO authenticated;

-- Cloud favorites belong to USER accounts only. ADMIN promotion hides existing
-- favorites but does not delete them; no automatic destructive migration is used.
GRANT SELECT ON TABLE public.favorites TO authenticated;
GRANT INSERT (user_id, destination_id) ON public.favorites TO authenticated;

GRANT INSERT (name, slug, short_description, full_description, region_code, category_code,
    address, price_type, price_information, facilities, operating_hours, operational_status,
    publication_status, latitude, longitude, featured_order) ON public.destinations TO authenticated;
GRANT UPDATE (name, slug, short_description, full_description, region_code, category_code,
    address, price_type, price_information, facilities, operating_hours, operational_status,
    publication_status, latitude, longitude, featured_order) ON public.destinations TO authenticated;
GRANT DELETE ON TABLE public.destinations TO authenticated;
GRANT INSERT (destination_id, storage_object_path, image_kind, slot)
    ON public.destination_images TO authenticated;
-- Image metadata ownership/path is immutable. Replacement inserts a new versioned
-- object and metadata row; deletion remains Admin-only and logged.
GRANT DELETE ON TABLE public.destination_images TO authenticated;
GRANT UPDATE (image_storage_path) ON public.regions, public.categories TO authenticated;
GRANT SELECT ON TABLE public.admin_activity_logs TO authenticated;

DROP POLICY IF EXISTS regions_public_read ON public.regions;
CREATE POLICY regions_public_read ON public.regions FOR SELECT TO anon, authenticated USING (true);
DROP POLICY IF EXISTS categories_public_read ON public.categories;
CREATE POLICY categories_public_read ON public.categories FOR SELECT TO anon, authenticated USING (true);
DROP POLICY IF EXISTS regions_admin_media_update ON public.regions;
CREATE POLICY regions_admin_media_update ON public.regions FOR UPDATE TO authenticated
USING (EXISTS (SELECT 1 FROM public.user_roles AS ur WHERE ur.user_id = (SELECT auth.uid()) AND ur.role = 'ADMIN'))
WITH CHECK (EXISTS (SELECT 1 FROM public.user_roles AS ur WHERE ur.user_id = (SELECT auth.uid()) AND ur.role = 'ADMIN'));
DROP POLICY IF EXISTS categories_admin_media_update ON public.categories;
CREATE POLICY categories_admin_media_update ON public.categories FOR UPDATE TO authenticated
USING (EXISTS (SELECT 1 FROM public.user_roles AS ur WHERE ur.user_id = (SELECT auth.uid()) AND ur.role = 'ADMIN'))
WITH CHECK (EXISTS (SELECT 1 FROM public.user_roles AS ur WHERE ur.user_id = (SELECT auth.uid()) AND ur.role = 'ADMIN'));
DROP POLICY IF EXISTS destinations_published_read ON public.destinations;
CREATE POLICY destinations_published_read ON public.destinations FOR SELECT TO anon, authenticated USING (publication_status = 'PUBLISHED');
DROP POLICY IF EXISTS destinations_admin_read ON public.destinations;
CREATE POLICY destinations_admin_read ON public.destinations FOR SELECT TO authenticated USING (
    EXISTS (SELECT 1 FROM public.user_roles AS ur WHERE ur.user_id = (SELECT auth.uid()) AND ur.role = 'ADMIN')
);
DROP POLICY IF EXISTS destinations_admin_insert ON public.destinations;
CREATE POLICY destinations_admin_insert ON public.destinations FOR INSERT TO authenticated WITH CHECK (
    EXISTS (SELECT 1 FROM public.user_roles AS ur WHERE ur.user_id = (SELECT auth.uid()) AND ur.role = 'ADMIN')
);
DROP POLICY IF EXISTS destinations_admin_update ON public.destinations;
CREATE POLICY destinations_admin_update ON public.destinations FOR UPDATE TO authenticated
USING (EXISTS (SELECT 1 FROM public.user_roles AS ur WHERE ur.user_id = (SELECT auth.uid()) AND ur.role = 'ADMIN'))
WITH CHECK (EXISTS (SELECT 1 FROM public.user_roles AS ur WHERE ur.user_id = (SELECT auth.uid()) AND ur.role = 'ADMIN'));
DROP POLICY IF EXISTS destinations_admin_delete ON public.destinations;
CREATE POLICY destinations_admin_delete ON public.destinations FOR DELETE TO authenticated USING (
    EXISTS (SELECT 1 FROM public.user_roles AS ur WHERE ur.user_id = (SELECT auth.uid()) AND ur.role = 'ADMIN')
);

DROP POLICY IF EXISTS destination_images_published_read ON public.destination_images;
CREATE POLICY destination_images_published_read ON public.destination_images FOR SELECT TO anon, authenticated USING (
    EXISTS (SELECT 1 FROM public.destinations AS d WHERE d.id = destination_id AND d.publication_status = 'PUBLISHED')
);
DROP POLICY IF EXISTS destination_images_admin_read ON public.destination_images;
CREATE POLICY destination_images_admin_read ON public.destination_images FOR SELECT TO authenticated USING (
    EXISTS (SELECT 1 FROM public.user_roles AS ur WHERE ur.user_id = (SELECT auth.uid()) AND ur.role = 'ADMIN')
);
DROP POLICY IF EXISTS destination_images_admin_insert ON public.destination_images;
CREATE POLICY destination_images_admin_insert ON public.destination_images FOR INSERT TO authenticated WITH CHECK (
    EXISTS (SELECT 1 FROM public.user_roles AS ur WHERE ur.user_id = (SELECT auth.uid()) AND ur.role = 'ADMIN')
);
DROP POLICY IF EXISTS destination_images_admin_update ON public.destination_images;
DROP POLICY IF EXISTS destination_images_admin_delete ON public.destination_images;
CREATE POLICY destination_images_admin_delete ON public.destination_images FOR DELETE TO authenticated USING (
    EXISTS (SELECT 1 FROM public.user_roles AS ur WHERE ur.user_id = (SELECT auth.uid()) AND ur.role = 'ADMIN')
);

DROP POLICY IF EXISTS profiles_own_read ON public.profiles;
CREATE POLICY profiles_own_read ON public.profiles FOR SELECT TO authenticated USING (user_id = (SELECT auth.uid()));
DROP POLICY IF EXISTS profiles_own_update ON public.profiles;
CREATE POLICY profiles_own_update ON public.profiles FOR UPDATE TO authenticated
USING (user_id = (SELECT auth.uid())) WITH CHECK (user_id = (SELECT auth.uid()));
DROP POLICY IF EXISTS user_roles_own_read ON public.user_roles;
CREATE POLICY user_roles_own_read ON public.user_roles FOR SELECT TO authenticated USING (user_id = (SELECT auth.uid()));

DROP POLICY IF EXISTS favorites_own_published_read ON public.favorites;
CREATE POLICY favorites_own_published_read ON public.favorites FOR SELECT TO authenticated USING (
    user_id = (SELECT auth.uid())
    AND EXISTS (SELECT 1 FROM public.user_roles AS ur WHERE ur.user_id = (SELECT auth.uid()) AND ur.role = 'USER')
    AND EXISTS (SELECT 1 FROM public.destinations AS d WHERE d.id = destination_id AND d.publication_status = 'PUBLISHED')
);
DROP POLICY IF EXISTS favorites_own_published_insert ON public.favorites;
CREATE POLICY favorites_own_published_insert ON public.favorites FOR INSERT TO authenticated WITH CHECK (
    user_id = (SELECT auth.uid())
    AND EXISTS (SELECT 1 FROM public.user_roles AS ur WHERE ur.user_id = (SELECT auth.uid()) AND ur.role = 'USER')
    AND EXISTS (SELECT 1 FROM public.destinations AS d WHERE d.id = destination_id AND d.publication_status = 'PUBLISHED')
);
-- No direct DELETE privilege/policy: a bounded USER-only RPC safely removes even a
-- favorite whose destination has become nonpublished, without reading that destination.
DROP POLICY IF EXISTS favorites_own_delete ON public.favorites;
DROP POLICY IF EXISTS admin_activity_logs_admin_read ON public.admin_activity_logs;
CREATE POLICY admin_activity_logs_admin_read ON public.admin_activity_logs FOR SELECT TO authenticated USING (
    EXISTS (SELECT 1 FROM public.user_roles AS ur WHERE ur.user_id = (SELECT auth.uid()) AND ur.role = 'ADMIN')
);

COMMIT;
