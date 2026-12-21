-- Forward-only integrity migration for the already deployed 2.0.3 schema.
-- Do not edit/re-run 20261211000100_initial_schema.sql.
-- NOT EXECUTED. Run after 002 and before Storage policies in 003.

BEGIN;

-- Paths are ownership-bound, flat/versioned object names. The filename suffix is a
-- UUID generated per upload so replacement creates a new immutable object path.
ALTER TABLE public.destination_images
    ADD CONSTRAINT destination_images_path_owned_by_destination CHECK (
        pg_catalog.cardinality(pg_catalog.string_to_array(storage_object_path, '/')) = 2
        AND (pg_catalog.string_to_array(storage_object_path, '/'))[1] = destination_id::text
        AND (pg_catalog.string_to_array(storage_object_path, '/'))[2] ~
            '^[a-z0-9][a-z0-9_-]{0,60}-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}[.](jpg|jpeg|png|webp)$'
    );

ALTER TABLE public.regions
    ADD CONSTRAINT regions_image_path_owned_by_code CHECK (
        image_storage_path IS NULL OR (
            pg_catalog.cardinality(pg_catalog.string_to_array(image_storage_path, '/')) = 3
            AND (pg_catalog.string_to_array(image_storage_path, '/'))[1] = 'regions'
            AND (pg_catalog.string_to_array(image_storage_path, '/'))[2] = code
            AND (pg_catalog.string_to_array(image_storage_path, '/'))[3] ~
                '^[a-z0-9][a-z0-9_-]{0,60}-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}[.](jpg|jpeg|png|webp)$'
        )
    );

ALTER TABLE public.categories
    ADD CONSTRAINT categories_image_path_owned_by_code CHECK (
        image_storage_path IS NULL OR (
            pg_catalog.cardinality(pg_catalog.string_to_array(image_storage_path, '/')) = 3
            AND (pg_catalog.string_to_array(image_storage_path, '/'))[1] = 'categories'
            AND (pg_catalog.string_to_array(image_storage_path, '/'))[2] = code
            AND (pg_catalog.string_to_array(image_storage_path, '/'))[3] ~
                '^[a-z0-9][a-z0-9_-]{0,60}-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}[.](jpg|jpeg|png|webp)$'
        )
    );

-- Metadata writes happen only after the exact private-bucket object exists. This
-- prevents cross-destination/reference pointers and dangling new metadata. Uploads
-- may temporarily leave an orphan if the DB write fails; it is never Guest/USER
-- readable and must be reconciled by a trusted cleanup workflow in Phase 2.7.
CREATE OR REPLACE FUNCTION bandoora_private.require_destination_image_object()
RETURNS trigger
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = ''
AS $function$
BEGIN
    IF TG_OP = 'UPDATE' AND (
        NEW.destination_id IS DISTINCT FROM OLD.destination_id
        OR NEW.storage_object_path IS DISTINCT FROM OLD.storage_object_path
    ) THEN
        RAISE EXCEPTION 'Destination image ownership and object path are immutable';
    END IF;
    IF NOT EXISTS (
        SELECT 1 FROM storage.objects AS o
        WHERE o.bucket_id = 'bandoora-destination-images'
          AND o.name = NEW.storage_object_path
          AND (pg_catalog.string_to_array(o.name, '/'))[1] = NEW.destination_id::text
    ) THEN
        RAISE EXCEPTION 'Destination image object must exist in its owning destination path';
    END IF;
    RETURN NEW;
END;
$function$;
ALTER FUNCTION bandoora_private.require_destination_image_object() OWNER TO postgres;
REVOKE ALL PRIVILEGES ON FUNCTION bandoora_private.require_destination_image_object()
    FROM PUBLIC, anon, authenticated, service_role;

CREATE OR REPLACE FUNCTION bandoora_private.require_reference_media_object()
RETURNS trigger
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = ''
AS $function$
DECLARE
    v_prefix text;
BEGIN
    v_prefix := CASE TG_TABLE_NAME WHEN 'regions' THEN 'regions' WHEN 'categories' THEN 'categories' ELSE NULL END;
    IF v_prefix IS NULL THEN
        RAISE EXCEPTION 'Unsupported reference media table';
    END IF;
    IF NEW.image_storage_path IS NOT NULL AND NOT EXISTS (
        SELECT 1 FROM storage.objects AS o
        WHERE o.bucket_id = 'bandoora-reference-media'
          AND o.name = NEW.image_storage_path
          AND (pg_catalog.string_to_array(o.name, '/'))[1] = v_prefix
          AND (pg_catalog.string_to_array(o.name, '/'))[2] = NEW.code
    ) THEN
        RAISE EXCEPTION 'Reference media object must exist under its owning code';
    END IF;
    RETURN NEW;
END;
$function$;
ALTER FUNCTION bandoora_private.require_reference_media_object() OWNER TO postgres;
REVOKE ALL PRIVILEGES ON FUNCTION bandoora_private.require_reference_media_object()
    FROM PUBLIC, anon, authenticated, service_role;

DROP TRIGGER IF EXISTS destination_images_require_object ON public.destination_images;
CREATE TRIGGER destination_images_require_object
    BEFORE INSERT OR UPDATE ON public.destination_images
    FOR EACH ROW EXECUTE FUNCTION bandoora_private.require_destination_image_object();
DROP TRIGGER IF EXISTS regions_require_reference_object ON public.regions;
CREATE TRIGGER regions_require_reference_object
    BEFORE INSERT OR UPDATE OF image_storage_path ON public.regions
    FOR EACH ROW EXECUTE FUNCTION bandoora_private.require_reference_media_object();
DROP TRIGGER IF EXISTS categories_require_reference_object ON public.categories;
CREATE TRIGGER categories_require_reference_object
    BEFORE INSERT OR UPDATE OF image_storage_path ON public.categories
    FOR EACH ROW EXECUTE FUNCTION bandoora_private.require_reference_media_object();

COMMIT;
