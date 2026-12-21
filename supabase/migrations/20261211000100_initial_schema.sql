-- Bandoora initial application schema (Phase 2.0.3A preparation)
-- Review locally before running in Supabase SQL Editor. This file has NOT been executed.
-- Run as the Supabase project administrator/postgres role on a clean project.

BEGIN;

CREATE SCHEMA bandoora_private;
REVOKE ALL ON SCHEMA bandoora_private FROM PUBLIC, anon, authenticated, service_role;

CREATE TABLE public.profiles (
    user_id uuid PRIMARY KEY REFERENCES auth.users (id) ON DELETE CASCADE,
    display_name text,
    created_at timestamptz NOT NULL DEFAULT pg_catalog.now(),
    updated_at timestamptz NOT NULL DEFAULT pg_catalog.now(),
    CONSTRAINT profiles_display_name_length CHECK (display_name IS NULL OR char_length(display_name) <= 120)
);

CREATE TABLE public.user_roles (
    user_id uuid PRIMARY KEY REFERENCES auth.users (id) ON DELETE CASCADE,
    role text NOT NULL DEFAULT 'USER',
    granted_by uuid REFERENCES auth.users (id) ON DELETE SET NULL,
    granted_at timestamptz NOT NULL DEFAULT pg_catalog.now(),
    CONSTRAINT user_roles_role_valid CHECK (role IN ('USER', 'ADMIN'))
);

CREATE TABLE public.regions (
    code text PRIMARY KEY,
    name text NOT NULL UNIQUE,
    slug text NOT NULL UNIQUE,
    image_storage_path text,
    display_order smallint NOT NULL,
    created_at timestamptz NOT NULL DEFAULT pg_catalog.now(),
    updated_at timestamptz NOT NULL DEFAULT pg_catalog.now(),
    CONSTRAINT regions_code_slug_nonempty CHECK (code <> '' AND slug <> ''),
    CONSTRAINT regions_image_path_nonempty CHECK (image_storage_path IS NULL OR btrim(image_storage_path) <> ''),
    CONSTRAINT regions_display_order_positive CHECK (display_order > 0)
);

CREATE TABLE public.categories (
    code text PRIMARY KEY,
    name text NOT NULL UNIQUE,
    slug text NOT NULL UNIQUE,
    image_storage_path text,
    display_order smallint NOT NULL,
    created_at timestamptz NOT NULL DEFAULT pg_catalog.now(),
    updated_at timestamptz NOT NULL DEFAULT pg_catalog.now(),
    CONSTRAINT categories_code_slug_nonempty CHECK (code <> '' AND slug <> ''),
    CONSTRAINT categories_image_path_nonempty CHECK (image_storage_path IS NULL OR btrim(image_storage_path) <> ''),
    CONSTRAINT categories_display_order_positive CHECK (display_order > 0)
);

CREATE TABLE public.destinations (
    id uuid PRIMARY KEY DEFAULT pg_catalog.gen_random_uuid(),
    name text NOT NULL,
    slug text NOT NULL UNIQUE,
    short_description text,
    full_description text,
    region_code text NOT NULL REFERENCES public.regions (code) ON UPDATE RESTRICT ON DELETE RESTRICT,
    category_code text NOT NULL REFERENCES public.categories (code) ON UPDATE RESTRICT ON DELETE RESTRICT,
    address text,
    price_type text NOT NULL,
    price_information text,
    facilities text[] NOT NULL DEFAULT ARRAY[]::text[],
    operating_hours text,
    operational_status text NOT NULL DEFAULT 'UNKNOWN',
    publication_status text NOT NULL DEFAULT 'DRAFT',
    latitude numeric(10, 7),
    longitude numeric(10, 7),
    featured_order smallint,
    created_at timestamptz NOT NULL DEFAULT pg_catalog.now(),
    updated_at timestamptz NOT NULL DEFAULT pg_catalog.now(),
    CONSTRAINT destinations_name_nonempty CHECK (btrim(name) <> ''),
    CONSTRAINT destinations_slug_nonempty CHECK (slug <> ''),
    CONSTRAINT destinations_price_type_valid CHECK (price_type IN ('FREE', 'PAID')),
    CONSTRAINT destinations_operational_status_valid
        CHECK (operational_status IN ('OPEN', 'TEMPORARILY_CLOSED', 'UNKNOWN')),
    CONSTRAINT destinations_publication_status_valid
        CHECK (publication_status IN ('PUBLISHED', 'DRAFT', 'HIDDEN', 'ARCHIVED')),
    CONSTRAINT destinations_coordinates_paired
        CHECK ((latitude IS NULL AND longitude IS NULL) OR (latitude IS NOT NULL AND longitude IS NOT NULL)),
    CONSTRAINT destinations_latitude_valid CHECK (latitude IS NULL OR latitude BETWEEN -90 AND 90),
    CONSTRAINT destinations_longitude_valid CHECK (longitude IS NULL OR longitude BETWEEN -180 AND 180),
    CONSTRAINT destinations_featured_order_valid CHECK (featured_order IS NULL OR featured_order > 0),
    CONSTRAINT destinations_featured_must_be_published
        CHECK (featured_order IS NULL OR publication_status = 'PUBLISHED'),
    CONSTRAINT destinations_facilities_no_nulls CHECK (array_position(facilities, NULL) IS NULL)
);

CREATE TABLE public.destination_images (
    id uuid PRIMARY KEY DEFAULT pg_catalog.gen_random_uuid(),
    destination_id uuid NOT NULL REFERENCES public.destinations (id) ON UPDATE RESTRICT ON DELETE RESTRICT,
    storage_object_path text NOT NULL UNIQUE,
    image_kind text NOT NULL,
    slot smallint NOT NULL,
    created_at timestamptz NOT NULL DEFAULT pg_catalog.now(),
    CONSTRAINT destination_images_kind_valid CHECK (image_kind IN ('MAIN', 'GALLERY')),
    CONSTRAINT destination_images_slot_valid CHECK (
        (image_kind = 'MAIN' AND slot = 0) OR (image_kind = 'GALLERY' AND slot BETWEEN 1 AND 3)
    ),
    CONSTRAINT destination_images_unique_slot UNIQUE (destination_id, slot),
    CONSTRAINT destination_images_path_nonempty CHECK (btrim(storage_object_path) <> '')
);

CREATE TABLE public.favorites (
    user_id uuid NOT NULL REFERENCES auth.users (id) ON UPDATE RESTRICT ON DELETE CASCADE,
    destination_id uuid NOT NULL REFERENCES public.destinations (id) ON UPDATE RESTRICT ON DELETE CASCADE,
    created_at timestamptz NOT NULL DEFAULT pg_catalog.now(),
    PRIMARY KEY (user_id, destination_id)
);

CREATE TABLE public.admin_activity_logs (
    id uuid PRIMARY KEY DEFAULT pg_catalog.gen_random_uuid(),
    actor_user_id uuid REFERENCES auth.users (id) ON UPDATE RESTRICT ON DELETE SET NULL,
    actor_role_snapshot text NOT NULL DEFAULT 'ADMIN',
    action_type text NOT NULL,
    entity_type text NOT NULL,
    entity_id text,
    entity_name_snapshot text,
    occurred_at timestamptz NOT NULL DEFAULT pg_catalog.now(),
    metadata jsonb NOT NULL DEFAULT '{}'::jsonb,
    CONSTRAINT admin_activity_actor_role_valid CHECK (actor_role_snapshot = 'ADMIN'),
    CONSTRAINT admin_activity_action_nonempty CHECK (btrim(action_type) <> ''),
    CONSTRAINT admin_activity_entity_nonempty CHECK (btrim(entity_type) <> ''),
    CONSTRAINT admin_activity_metadata_object CHECK (jsonb_typeof(metadata) = 'object')
);

CREATE INDEX destinations_public_region_category_idx
    ON public.destinations (region_code, category_code)
    WHERE publication_status = 'PUBLISHED';
CREATE INDEX destinations_public_name_idx
    ON public.destinations (name)
    WHERE publication_status = 'PUBLISHED';
CREATE UNIQUE INDEX destinations_featured_order_unique_idx
    ON public.destinations (featured_order)
    WHERE featured_order IS NOT NULL;
CREATE INDEX destination_images_destination_idx ON public.destination_images (destination_id);
CREATE INDEX favorites_destination_idx ON public.favorites (destination_id);
CREATE INDEX admin_activity_logs_occurred_idx ON public.admin_activity_logs (occurred_at DESC);
CREATE INDEX admin_activity_logs_entity_idx ON public.admin_activity_logs (entity_type, entity_id);

ALTER TABLE public.profiles ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.user_roles ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.regions ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.categories ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.destinations ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.destination_images ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.favorites ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.admin_activity_logs ENABLE ROW LEVEL SECURITY;

-- Deny client API table access until explicit least-privilege policies are reviewed in Phase 2.0.4.
REVOKE ALL ON TABLE
    public.profiles,
    public.user_roles,
    public.regions,
    public.categories,
    public.destinations,
    public.destination_images,
    public.favorites,
    public.admin_activity_logs
FROM PUBLIC, anon, authenticated, service_role;

ALTER DEFAULT PRIVILEGES FOR ROLE postgres IN SCHEMA public
    REVOKE ALL ON TABLES FROM PUBLIC, anon, authenticated, service_role;
ALTER DEFAULT PRIVILEGES FOR ROLE postgres IN SCHEMA public
    REVOKE EXECUTE ON FUNCTIONS FROM PUBLIC, anon, authenticated, service_role;

CREATE OR REPLACE FUNCTION bandoora_private.set_updated_at()
RETURNS trigger
LANGUAGE plpgsql
SECURITY INVOKER
SET search_path = ''
AS $function$
BEGIN
    NEW.updated_at := pg_catalog.now();
    RETURN NEW;
END;
$function$;
ALTER FUNCTION bandoora_private.set_updated_at() OWNER TO postgres;
REVOKE ALL ON FUNCTION bandoora_private.set_updated_at() FROM PUBLIC, anon, authenticated, service_role;

CREATE TRIGGER profiles_set_updated_at BEFORE UPDATE ON public.profiles
    FOR EACH ROW EXECUTE FUNCTION bandoora_private.set_updated_at();
CREATE TRIGGER regions_set_updated_at BEFORE UPDATE ON public.regions
    FOR EACH ROW EXECUTE FUNCTION bandoora_private.set_updated_at();
CREATE TRIGGER categories_set_updated_at BEFORE UPDATE ON public.categories
    FOR EACH ROW EXECUTE FUNCTION bandoora_private.set_updated_at();
CREATE TRIGGER destinations_set_updated_at BEFORE UPDATE ON public.destinations
    FOR EACH ROW EXECUTE FUNCTION bandoora_private.set_updated_at();

CREATE OR REPLACE FUNCTION bandoora_private.bootstrap_auth_user()
RETURNS trigger
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = ''
AS $function$
BEGIN
    INSERT INTO public.profiles (user_id, display_name)
    VALUES (
        NEW.id,
        pg_catalog.left(
            NULLIF(pg_catalog.btrim(NEW.raw_user_meta_data ->> 'display_name'), ''),
            120
        )
    )
    ON CONFLICT (user_id) DO NOTHING;

    -- Role is deliberately fixed to USER. No metadata or client claim can create an Admin.
    INSERT INTO public.user_roles (user_id, role)
    VALUES (NEW.id, 'USER')
    ON CONFLICT (user_id) DO NOTHING;
    RETURN NEW;
END;
$function$;
ALTER FUNCTION bandoora_private.bootstrap_auth_user() OWNER TO postgres;
REVOKE ALL ON FUNCTION bandoora_private.bootstrap_auth_user() FROM PUBLIC, anon, authenticated, service_role;

CREATE TRIGGER on_auth_user_created_bandoora
    AFTER INSERT ON auth.users
    FOR EACH ROW EXECUTE FUNCTION bandoora_private.bootstrap_auth_user();

COMMIT;
