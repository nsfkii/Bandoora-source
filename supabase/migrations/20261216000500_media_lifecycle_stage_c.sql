-- Bandoora Phase 2.7.4B.1, Stage C final write boundary.
-- PREPARED ONLY. Apply only after Stage A, Edge Function deployment, and Stage B
-- Android RPC integration have been independently verified. This closes legacy
-- direct writes and enables the outbox worker in one transaction.
-- Preflight must confirm there are no unreviewed Storage write policies on
-- storage.objects; only the two named Admin INSERT policies are permitted.
-- The pg_get_expr checks below are structural guards only. Before execution,
-- compare every actual policy definition with the reviewed contract using
-- verification/preflight_media_lifecycle_policies.sql. Do not infer semantic
-- equivalence from LIKE/strpos fragments.

BEGIN;

GRANT USAGE ON SCHEMA bandoora_private TO authenticated;

DO $preflight$
BEGIN
    IF to_regclass('bandoora_private.media_lifecycle_control') IS NULL
       OR to_regprocedure('bandoora_private.destination_upload_is_active(text)') IS NULL
       OR to_regprocedure('public.finish_destination_image_operation(uuid)') IS NULL THEN
        RAISE EXCEPTION 'Stage A media lifecycle infrastructure is missing';
    END IF;
    IF EXISTS (
        SELECT 1 FROM pg_catalog.pg_policy AS p
        WHERE p.polrelid = 'storage.objects'::regclass
          AND p.polcmd IN ('d', '*')
    ) THEN
        RAISE EXCEPTION 'Review every storage.objects DELETE/ALL policy before Stage C';
    END IF;
    IF EXISTS (
        SELECT 1 FROM pg_catalog.pg_policy AS p
        WHERE p.polrelid = 'storage.objects'::regclass
          AND p.polcmd IN ('a', 'w', 'd', '*')
          AND NOT (p.polcmd='a' AND p.polname IN ('bandoora_destination_admin_insert', 'bandoora_reference_admin_insert'))
    ) THEN
        RAISE EXCEPTION 'Review every storage.objects INSERT/UPDATE/DELETE/ALL policy before Stage C';
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_catalog.pg_policy p
        WHERE p.polrelid='storage.objects'::regclass AND p.polname='bandoora_reference_admin_insert'
          AND p.polcmd='a' AND p.polpermissive AND p.polqual IS NULL
          AND p.polroles=ARRAY[(SELECT oid FROM pg_catalog.pg_roles WHERE rolname='authenticated')::oid]
          AND pg_catalog.pg_get_expr(p.polwithcheck,p.polrelid) LIKE '%bucket_id = ''bandoora-reference-media''%'
          AND pg_catalog.pg_get_expr(p.polwithcheck,p.polrelid) LIKE '%cardinality(storage.foldername(name)) = 2%'
          AND pg_catalog.pg_get_expr(p.polwithcheck,p.polrelid) LIKE '%storage.foldername(name))[1] = ANY%'
          AND pg_catalog.pg_get_expr(p.polwithcheck,p.polrelid) LIKE '%storage.filename(name) ~%'
          AND pg_catalog.strpos(pg_catalog.pg_get_expr(p.polwithcheck,p.polrelid),'^[a-z0-9][a-z0-9_-]{0,60}-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}[.](jpg|jpeg|png|webp)$') > 0
          AND pg_catalog.pg_get_expr(p.polwithcheck,p.polrelid) LIKE '%FROM regions%'
          AND pg_catalog.pg_get_expr(p.polwithcheck,p.polrelid) LIKE '%r.code = (storage.foldername(objects.name))[2]%'
          AND pg_catalog.pg_get_expr(p.polwithcheck,p.polrelid) LIKE '%FROM categories%'
          AND pg_catalog.pg_get_expr(p.polwithcheck,p.polrelid) LIKE '%c.code = (storage.foldername(objects.name))[2]%'
          AND pg_catalog.pg_get_expr(p.polwithcheck,p.polrelid) LIKE '%auth.uid()%'
          AND pg_catalog.pg_get_expr(p.polwithcheck,p.polrelid) LIKE '%role = ''ADMIN''%'
          AND (length(pg_catalog.pg_get_expr(p.polwithcheck,p.polrelid))
             - length(replace(pg_catalog.pg_get_expr(p.polwithcheck,p.polrelid),' OR ',''))) / 4 = 1
    ) THEN
        RAISE EXCEPTION 'Reference-media INSERT policy does not match the approved bucket/folder/name/ownership/Admin boundary';
    END IF;
    IF EXISTS (SELECT 1 FROM pg_catalog.pg_policy p WHERE p.polrelid='storage.objects'::regclass
        AND p.polcmd IN ('a','w','d','*') AND p.polname IN ('bandoora_destination_admin_insert','bandoora_reference_admin_insert')
        AND (p.polcmd <> 'a' OR NOT p.polpermissive OR p.polqual IS NOT NULL
          OR p.polroles <> ARRAY[(SELECT oid FROM pg_catalog.pg_roles WHERE rolname='authenticated')::oid]
          OR p.polwithcheck IS NULL)) THEN
        RAISE EXCEPTION 'An approved-name Storage write policy has unexpected command, role, or permissive shape';
    END IF;
    IF EXISTS (SELECT 1 FROM (VALUES
        ('bandoora_destination_published_read'),('bandoora_destination_admin_read'),
        ('bandoora_reference_published_read'),('bandoora_reference_admin_read')) n(policy_name)
        WHERE NOT EXISTS (SELECT 1 FROM pg_catalog.pg_policy p WHERE p.polrelid='storage.objects'::regclass
            AND p.polname=n.policy_name AND p.polcmd='r' AND p.polqual IS NOT NULL)) THEN
        RAISE EXCEPTION 'An approved public/reference/Admin Storage read policy is missing';
    END IF;
    IF NOT EXISTS (SELECT 1 FROM storage.buckets WHERE id = 'bandoora-destination-images' AND public IS FALSE) THEN
        RAISE EXCEPTION 'Approved private destination bucket is missing';
    END IF;
    IF EXISTS (
        SELECT 1 FROM bandoora_private.media_lifecycle_control
        WHERE singleton AND (worker_enabled OR write_boundary_enforced)
    ) THEN
        RAISE EXCEPTION 'Unexpected lifecycle activation state';
    END IF;
END;
$preflight$;

-- End the legacy direct metadata write path for API clients.
REVOKE INSERT, UPDATE, DELETE ON TABLE public.destination_images FROM authenticated;
REVOKE INSERT (destination_id, storage_object_path, image_kind, slot)
    ON TABLE public.destination_images FROM authenticated;
REVOKE INSERT (id, destination_id, storage_object_path, image_kind, slot, created_at),
    UPDATE (id, destination_id, storage_object_path, image_kind, slot, created_at)
    ON TABLE public.destination_images FROM authenticated;
DROP POLICY IF EXISTS destination_images_admin_insert ON public.destination_images;
DROP POLICY IF EXISTS destination_images_admin_delete ON public.destination_images;

-- Permanent destination removal is available only through the archived-only RPC.
REVOKE DELETE ON TABLE public.destinations FROM authenticated;
DROP POLICY IF EXISTS destinations_admin_delete ON public.destinations;

-- Upload is now possible only for a preregistered, unexpired immutable operation.
-- Existing object names remain flat UUID-owned paths and accept JPEG only.
DROP POLICY IF EXISTS bandoora_destination_admin_insert ON storage.objects;
CREATE POLICY bandoora_destination_admin_insert ON storage.objects
    FOR INSERT TO authenticated WITH CHECK (
        objects.bucket_id = 'bandoora-destination-images'
        AND pg_catalog.cardinality(storage.foldername(objects.name)) = 1
        AND (storage.foldername(objects.name))[1] ~ '^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$'
        AND storage.filename(objects.name) ~ '^[a-z0-9][a-z0-9_-]{0,60}-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}[.]jpg$'
        AND EXISTS (SELECT 1 FROM public.destinations AS d
                    WHERE d.id::text = (storage.foldername(objects.name))[1])
        AND EXISTS (SELECT 1 FROM public.user_roles AS ur
                    WHERE ur.user_id = (SELECT auth.uid()) AND ur.role = 'ADMIN')
        AND bandoora_private.destination_upload_is_active(objects.name)
    );

-- Do not add client DELETE policies. The Edge Function Storage API worker is the
-- only removal path and accepts queue claims, never caller-provided object paths.
UPDATE bandoora_private.media_lifecycle_control
SET write_boundary_enforced = true, worker_enabled = true, changed_at = pg_catalog.now()
WHERE singleton AND NOT write_boundary_enforced AND NOT worker_enabled;

DO $postflight$
BEGIN
    IF NOT (SELECT worker_enabled AND write_boundary_enforced
            FROM bandoora_private.media_lifecycle_control WHERE singleton) THEN
        RAISE EXCEPTION 'Stage C activation failed';
    END IF;
    IF has_table_privilege('authenticated', 'public.destination_images', 'INSERT')
       OR has_table_privilege('authenticated', 'public.destination_images', 'DELETE')
       OR has_table_privilege('authenticated', 'public.destination_images', 'UPDATE')
       OR has_table_privilege('authenticated', 'public.destinations', 'DELETE') THEN
        RAISE EXCEPTION 'Legacy direct write privilege remains';
    END IF;
    IF EXISTS (SELECT 1 FROM pg_catalog.pg_attribute a
        WHERE a.attrelid='public.destination_images'::regclass AND a.attnum>0 AND NOT a.attisdropped
          AND (has_column_privilege('authenticated','public.destination_images',a.attname,'INSERT')
            OR has_column_privilege('authenticated','public.destination_images',a.attname,'UPDATE'))) THEN
        RAISE EXCEPTION 'Column-level direct metadata write privilege remains';
    END IF;
    IF EXISTS (SELECT 1 FROM pg_catalog.pg_policy p WHERE p.polrelid='storage.objects'::regclass
        AND p.polcmd IN ('w','d','*')) THEN
        RAISE EXCEPTION 'Storage UPDATE/DELETE/ALL policy remains';
    END IF;
    IF EXISTS (SELECT 1 FROM pg_catalog.pg_policy p WHERE p.polrelid='storage.objects'::regclass
        AND p.polcmd='a' AND p.polname NOT IN ('bandoora_destination_admin_insert','bandoora_reference_admin_insert')) THEN
        RAISE EXCEPTION 'Unexpected Storage INSERT policy remains';
    END IF;
END;
$postflight$;

COMMIT;
