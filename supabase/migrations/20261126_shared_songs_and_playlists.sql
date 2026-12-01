-- Cross-device song and playlist sharing schema for Spoopify (`https://open.spoopify/song/<id>` & `https://open.spoopify/playlist/<id>`)
-- Apply via Supabase SQL Editor or `supabase db push`.

CREATE SCHEMA IF NOT EXISTS private;
REVOKE ALL ON SCHEMA private FROM PUBLIC, anon, authenticated;

CREATE TABLE IF NOT EXISTS public.shared_songs (
    share_id TEXT PRIMARY KEY CHECK (share_id ~ '^[A-Za-z0-9_-]{8,40}$'),
    title TEXT NOT NULL CHECK (char_length(btrim(title)) BETWEEN 1 AND 240),
    artist TEXT NOT NULL DEFAULT 'Unknown Artist' CHECK (char_length(artist) <= 240),
    album TEXT NOT NULL DEFAULT '' CHECK (char_length(album) <= 240),
    duration_ms BIGINT NOT NULL DEFAULT 0 CHECK (duration_ms >= 0 AND duration_ms <= 86400000),
    artwork_url TEXT CHECK (artwork_url IS NULL OR artwork_url ~* '^https?://'),
    resolve_query TEXT NOT NULL CHECK (char_length(btrim(resolve_query)) BETWEEN 1 AND 300),
    source_url TEXT CHECK (source_url IS NULL OR source_url ~* '^https?://'),
    mime_hint TEXT NOT NULL DEFAULT 'audio/mpeg' CHECK (char_length(mime_hint) <= 64),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE IF NOT EXISTS public.shared_playlists (
    share_id TEXT PRIMARY KEY CHECK (share_id ~ '^[A-Za-z0-9_-]{8,40}$'),
    name TEXT NOT NULL CHECK (char_length(btrim(name)) BETWEEN 1 AND 200),
    description TEXT NOT NULL DEFAULT '' CHECK (char_length(description) <= 500),
    artwork_url TEXT CHECK (artwork_url IS NULL OR artwork_url ~* '^https?://'),
    tracks JSONB NOT NULL DEFAULT '[]'::jsonb CHECK (jsonb_typeof(tracks) = 'array' AND jsonb_array_length(tracks) <= 250),
    track_count INTEGER NOT NULL DEFAULT 0 CHECK (track_count >= 0 AND track_count <= 250),
    total_duration_ms BIGINT NOT NULL DEFAULT 0 CHECK (total_duration_ms >= 0),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE IF NOT EXISTS private.share_secrets (
    share_kind TEXT NOT NULL CHECK (share_kind IN ('song', 'playlist')),
    share_id TEXT NOT NULL,
    owner_token_hash TEXT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (share_kind, share_id)
);

-- Enable strict Row Level Security with zero direct table access for PUBLIC, anon, or authenticated.
-- All reads and writes go through validated SECURITY DEFINER RPC functions below.
ALTER TABLE public.shared_songs ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.shared_playlists ENABLE ROW LEVEL SECURITY;
ALTER TABLE private.share_secrets ENABLE ROW LEVEL SECURITY;

REVOKE ALL ON TABLE public.shared_songs FROM PUBLIC, anon, authenticated;
REVOKE ALL ON TABLE public.shared_playlists FROM PUBLIC, anon, authenticated;
REVOKE ALL ON TABLE private.share_secrets FROM PUBLIC, anon, authenticated;

-- Remove any previously created permissive public read policies so direct table scans remain blocked.
DROP POLICY IF EXISTS "Public can read shared songs by link" ON public.shared_songs;
DROP POLICY IF EXISTS "Public can read shared playlists by link" ON public.shared_playlists;

CREATE OR REPLACE FUNCTION public.publish_shared_song(
    p_share_id TEXT,
    p_owner_secret TEXT,
    p_title TEXT,
    p_artist TEXT DEFAULT 'Unknown Artist',
    p_album TEXT DEFAULT '',
    p_duration_ms BIGINT DEFAULT 0,
    p_artwork_url TEXT DEFAULT NULL,
    p_resolve_query TEXT DEFAULT NULL,
    p_source_url TEXT DEFAULT NULL,
    p_mime_hint TEXT DEFAULT 'audio/mpeg'
)
RETURNS public.shared_songs
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, private, pg_catalog
AS $$
DECLARE
    v_secret_hash TEXT;
    v_existing_hash TEXT;
    v_clean_art TEXT;
    v_clean_src TEXT;
    v_clean_title TEXT;
    v_clean_artist TEXT;
    v_clean_query TEXT;
    v_result public.shared_songs;
BEGIN
    IF p_share_id IS NULL OR p_share_id !~ '^[A-Za-z0-9_-]{8,40}$' THEN
        RAISE EXCEPTION 'Invalid share_id format';
    END IF;
    IF p_owner_secret IS NULL OR char_length(p_owner_secret) < 12 THEN
        RAISE EXCEPTION 'Invalid owner secret';
    END IF;

    -- PostgreSQL built-in core function (pg_catalog.sha256, available since PG 11; verified on PG 17.12).
    v_secret_hash := encode(pg_catalog.sha256(convert_to(p_owner_secret, 'UTF8')), 'hex');
    v_clean_title := left(btrim(COALESCE(p_title, '')), 240);
    IF char_length(v_clean_title) = 0 THEN
        RAISE EXCEPTION 'Song title is required';
    END IF;

    v_clean_artist := left(COALESCE(NULLIF(btrim(p_artist), ''), 'Unknown Artist'), 240);
    v_clean_art := CASE WHEN p_artwork_url ~* '^https?://' THEN p_artwork_url ELSE NULL END;
    v_clean_src := CASE WHEN p_source_url ~* '^https?://' THEN p_source_url ELSE NULL END;
    v_clean_query := left(COALESCE(NULLIF(btrim(p_resolve_query), ''), v_clean_artist || ' - ' || v_clean_title || ' Official Audio'), 300);

    INSERT INTO private.share_secrets (share_kind, share_id, owner_token_hash)
    VALUES ('song', p_share_id, v_secret_hash)
    ON CONFLICT (share_kind, share_id) DO NOTHING;

    SELECT owner_token_hash INTO v_existing_hash
    FROM private.share_secrets
    WHERE share_kind = 'song' AND share_id = p_share_id
    FOR UPDATE;

    IF v_existing_hash IS DISTINCT FROM v_secret_hash THEN
        RAISE EXCEPTION 'Share link ownership mismatch';
    END IF;

    INSERT INTO public.shared_songs (
        share_id, title, artist, album, duration_ms, artwork_url, resolve_query, source_url, mime_hint, updated_at
    ) VALUES (
        p_share_id,
        v_clean_title,
        v_clean_artist,
        left(COALESCE(btrim(p_album), ''), 240),
        GREATEST(0, LEAST(COALESCE(p_duration_ms, 0), 86400000)),
        v_clean_art,
        v_clean_query,
        v_clean_src,
        left(COALESCE(NULLIF(btrim(p_mime_hint), ''), 'audio/mpeg'), 64),
        now()
    )
    ON CONFLICT (share_id) DO UPDATE SET
        title = EXCLUDED.title,
        artist = EXCLUDED.artist,
        album = EXCLUDED.album,
        duration_ms = EXCLUDED.duration_ms,
        artwork_url = COALESCE(EXCLUDED.artwork_url, public.shared_songs.artwork_url),
        resolve_query = EXCLUDED.resolve_query,
        source_url = COALESCE(EXCLUDED.source_url, public.shared_songs.source_url),
        mime_hint = EXCLUDED.mime_hint,
        updated_at = now()
    RETURNING * INTO v_result;

    RETURN v_result;
END;
$$;

CREATE OR REPLACE FUNCTION public.publish_shared_playlist(
    p_share_id TEXT,
    p_owner_secret TEXT,
    p_name TEXT,
    p_description TEXT DEFAULT '',
    p_artwork_url TEXT DEFAULT NULL,
    p_tracks JSONB DEFAULT '[]'::jsonb,
    p_total_duration_ms BIGINT DEFAULT 0
)
RETURNS public.shared_playlists
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, private, pg_catalog
AS $$
DECLARE
    v_secret_hash TEXT;
    v_existing_hash TEXT;
    v_clean_name TEXT;
    v_clean_art TEXT;
    v_tracks_arr JSONB;
    v_result public.shared_playlists;
BEGIN
    IF p_share_id IS NULL OR p_share_id !~ '^[A-Za-z0-9_-]{8,40}$' THEN
        RAISE EXCEPTION 'Invalid share_id format';
    END IF;
    IF p_owner_secret IS NULL OR char_length(p_owner_secret) < 12 THEN
        RAISE EXCEPTION 'Invalid owner secret';
    END IF;

    -- PostgreSQL built-in core function (pg_catalog.sha256, available since PG 11; verified on PG 17.12).
    v_secret_hash := encode(pg_catalog.sha256(convert_to(p_owner_secret, 'UTF8')), 'hex');
    v_clean_name := left(btrim(COALESCE(p_name, '')), 200);
    IF char_length(v_clean_name) = 0 THEN
        RAISE EXCEPTION 'Playlist name is required';
    END IF;

    v_tracks_arr := COALESCE(p_tracks, '[]'::jsonb);
    IF jsonb_typeof(v_tracks_arr) <> 'array' THEN
        RAISE EXCEPTION 'Tracks payload must be a JSON array';
    END IF;
    IF jsonb_array_length(v_tracks_arr) > 250 THEN
        RAISE EXCEPTION 'Shared playlist supports at most 250 tracks';
    END IF;

    v_clean_art := CASE WHEN p_artwork_url ~* '^https?://' THEN p_artwork_url ELSE NULL END;

    INSERT INTO private.share_secrets (share_kind, share_id, owner_token_hash)
    VALUES ('playlist', p_share_id, v_secret_hash)
    ON CONFLICT (share_kind, share_id) DO NOTHING;

    SELECT owner_token_hash INTO v_existing_hash
    FROM private.share_secrets
    WHERE share_kind = 'playlist' AND share_id = p_share_id
    FOR UPDATE;

    IF v_existing_hash IS DISTINCT FROM v_secret_hash THEN
        RAISE EXCEPTION 'Share link ownership mismatch';
    END IF;

    INSERT INTO public.shared_playlists (
        share_id, name, description, artwork_url, tracks, track_count, total_duration_ms, updated_at
    ) VALUES (
        p_share_id,
        v_clean_name,
        left(COALESCE(btrim(p_description), ''), 500),
        v_clean_art,
        v_tracks_arr,
        jsonb_array_length(v_tracks_arr),
        GREATEST(0, COALESCE(p_total_duration_ms, 0)),
        now()
    )
    ON CONFLICT (share_id) DO UPDATE SET
        name = EXCLUDED.name,
        description = EXCLUDED.description,
        artwork_url = COALESCE(EXCLUDED.artwork_url, public.shared_playlists.artwork_url),
        tracks = EXCLUDED.tracks,
        track_count = EXCLUDED.track_count,
        total_duration_ms = EXCLUDED.total_duration_ms,
        updated_at = now()
    RETURNING * INTO v_result;

    RETURN v_result;
END;
$$;

DROP FUNCTION IF EXISTS public.get_shared_song(TEXT);
CREATE FUNCTION public.get_shared_song(p_share_id TEXT)
RETURNS SETOF public.shared_songs
LANGUAGE sql
STABLE
SECURITY DEFINER
SET search_path = public, pg_catalog
AS $$
    SELECT share_id, title, artist, album, duration_ms, artwork_url, resolve_query, source_url, mime_hint, created_at, updated_at
    FROM public.shared_songs
    WHERE p_share_id IS NOT NULL
      AND p_share_id ~ '^[A-Za-z0-9_-]{8,40}$'
      AND share_id = p_share_id
    LIMIT 1;
$$;

DROP FUNCTION IF EXISTS public.get_shared_playlist(TEXT);
CREATE FUNCTION public.get_shared_playlist(p_share_id TEXT)
RETURNS SETOF public.shared_playlists
LANGUAGE sql
STABLE
SECURITY DEFINER
SET search_path = public, pg_catalog
AS $$
    SELECT share_id, name, description, artwork_url, tracks, track_count, total_duration_ms, created_at, updated_at
    FROM public.shared_playlists
    WHERE p_share_id IS NOT NULL
      AND p_share_id ~ '^[A-Za-z0-9_-]{8,40}$'
      AND share_id = p_share_id
    LIMIT 1;
$$;

REVOKE ALL ON FUNCTION public.publish_shared_song(TEXT, TEXT, TEXT, TEXT, TEXT, BIGINT, TEXT, TEXT, TEXT, TEXT) FROM PUBLIC;
REVOKE ALL ON FUNCTION public.publish_shared_playlist(TEXT, TEXT, TEXT, TEXT, TEXT, JSONB, BIGINT) FROM PUBLIC;
REVOKE ALL ON FUNCTION public.get_shared_song(TEXT) FROM PUBLIC;
REVOKE ALL ON FUNCTION public.get_shared_playlist(TEXT) FROM PUBLIC;

GRANT EXECUTE ON FUNCTION public.publish_shared_song(TEXT, TEXT, TEXT, TEXT, TEXT, BIGINT, TEXT, TEXT, TEXT, TEXT) TO anon, authenticated;
GRANT EXECUTE ON FUNCTION public.publish_shared_playlist(TEXT, TEXT, TEXT, TEXT, TEXT, JSONB, BIGINT) TO anon, authenticated;
GRANT EXECUTE ON FUNCTION public.get_shared_song(TEXT) TO anon, authenticated;
GRANT EXECUTE ON FUNCTION public.get_shared_playlist(TEXT) TO anon, authenticated;

NOTIFY pgrst, 'reload schema';
