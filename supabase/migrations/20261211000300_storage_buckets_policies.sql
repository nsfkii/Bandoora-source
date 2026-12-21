-- Bandoora Phase 2.0.4A revision: private Storage buckets and scoped object policies.
-- NOT EXECUTED. Execute only after database grants/RLS and media path integrity 00250.
-- Storage project-wide limits/API behavior must be checked manually before execution.

BEGIN;

INSERT INTO storage.buckets (id, name, public, file_size_limit, allowed_mime_types)
VALUES
    ('bandoora-destination-images', 'bandoora-destination-images', false, 5242880,
        ARRAY['image/jpeg', 'image/png', 'image/webp']::text[]),
    ('bandoora-reference-media', 'bandoora-reference-media', false, 5242880,
        ARRAY['image/jpeg', 'image/png', 'image/webp']::text[])
ON CONFLICT (id) DO NOTHING;

DO $bucket_config_guard$
BEGIN
    IF (SELECT count(*) FROM storage.buckets
        WHERE id IN ('bandoora-destination-images', 'bandoora-reference-media')
          AND public IS FALSE
          AND file_size_limit = 5242880
          AND allowed_mime_types = ARRAY['image/jpeg', 'image/png', 'image/webp']::text[]) <> 2 THEN
        RAISE EXCEPTION 'Bandoora Storage bucket configuration mismatch; inspect existing buckets and stop';
    END IF;
END;
$bucket_config_guard$;

-- Each bucket's files use an immutable versioned filename ending in a UUID.
-- Replacing an image means uploading a new object and changing only its metadata
-- pointer (reference media), or inserting a new image row; direct object UPDATE and
-- DELETE are not allowed to API clients. No UPSERT is intended.
DROP POLICY IF EXISTS bandoora_destination_published_read ON storage.objects;
CREATE POLICY bandoora_destination_published_read ON storage.objects
    FOR SELECT TO anon, authenticated USING (
        objects.bucket_id = 'bandoora-destination-images'
        AND EXISTS (
            SELECT 1 FROM public.destination_images AS di
            JOIN public.destinations AS d ON d.id = di.destination_id
            WHERE di.storage_object_path = objects.name
              AND di.destination_id::text = (storage.foldername(objects.name))[1]
              AND d.publication_status = 'PUBLISHED'
        )
    );

DROP POLICY IF EXISTS bandoora_destination_admin_read ON storage.objects;
CREATE POLICY bandoora_destination_admin_read ON storage.objects
    FOR SELECT TO authenticated USING (
        objects.bucket_id = 'bandoora-destination-images'
        AND EXISTS (SELECT 1 FROM public.user_roles AS ur
                    WHERE ur.user_id = (SELECT auth.uid()) AND ur.role = 'ADMIN')
    );

DROP POLICY IF EXISTS bandoora_destination_admin_insert ON storage.objects;
CREATE POLICY bandoora_destination_admin_insert ON storage.objects
    FOR INSERT TO authenticated WITH CHECK (
        objects.bucket_id = 'bandoora-destination-images'
        AND cardinality(storage.foldername(objects.name)) = 1
        AND (storage.foldername(objects.name))[1] ~ '^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$'
        AND storage.filename(objects.name) ~ '^[a-z0-9][a-z0-9_-]{0,60}-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}[.](jpg|jpeg|png|webp)$'
        AND EXISTS (SELECT 1 FROM public.destinations AS d
                    WHERE d.id::text = (storage.foldername(objects.name))[1])
        AND EXISTS (SELECT 1 FROM public.user_roles AS ur
                    WHERE ur.user_id = (SELECT auth.uid()) AND ur.role = 'ADMIN')
    );

DROP POLICY IF EXISTS bandoora_reference_published_read ON storage.objects;
CREATE POLICY bandoora_reference_published_read ON storage.objects
    FOR SELECT TO anon, authenticated USING (
        objects.bucket_id = 'bandoora-reference-media'
        AND (
            EXISTS (SELECT 1 FROM public.regions AS r WHERE r.image_storage_path = objects.name)
            OR EXISTS (SELECT 1 FROM public.categories AS c WHERE c.image_storage_path = objects.name)
        )
    );

DROP POLICY IF EXISTS bandoora_reference_admin_read ON storage.objects;
CREATE POLICY bandoora_reference_admin_read ON storage.objects
    FOR SELECT TO authenticated USING (
        objects.bucket_id = 'bandoora-reference-media'
        AND EXISTS (SELECT 1 FROM public.user_roles AS ur
                    WHERE ur.user_id = (SELECT auth.uid()) AND ur.role = 'ADMIN')
    );

DROP POLICY IF EXISTS bandoora_reference_admin_insert ON storage.objects;
CREATE POLICY bandoora_reference_admin_insert ON storage.objects
    FOR INSERT TO authenticated WITH CHECK (
        objects.bucket_id = 'bandoora-reference-media'
        AND cardinality(storage.foldername(objects.name)) = 2
        AND (storage.foldername(objects.name))[1] IN ('regions', 'categories')
        AND storage.filename(objects.name) ~ '^[a-z0-9][a-z0-9_-]{0,60}-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}[.](jpg|jpeg|png|webp)$'
        AND (
            ((storage.foldername(objects.name))[1] = 'regions'
             AND EXISTS (SELECT 1 FROM public.regions AS r WHERE r.code = (storage.foldername(objects.name))[2]))
            OR
            ((storage.foldername(objects.name))[1] = 'categories'
             AND EXISTS (SELECT 1 FROM public.categories AS c WHERE c.code = (storage.foldername(objects.name))[2]))
        )
        AND EXISTS (SELECT 1 FROM public.user_roles AS ur
                    WHERE ur.user_id = (SELECT auth.uid()) AND ur.role = 'ADMIN')
    );

-- Deliberately no client UPDATE/DELETE policies, including for Admin. Supabase RLS
-- policies are permissive by default and combine with OR; review all other policies
-- on storage.objects before execution for overlap with either bucket.

COMMIT;
