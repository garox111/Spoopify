-- Live Listening Activity status ("Listening to <track> - <artist>") on public.profiles

ALTER TABLE public.profiles
    ADD COLUMN IF NOT EXISTS now_playing_title text,
    ADD COLUMN IF NOT EXISTS now_playing_artist text,
    ADD COLUMN IF NOT EXISTS now_playing_updated_at timestamptz;

DROP FUNCTION IF EXISTS public.update_presence_heartbeat(boolean);

CREATE OR REPLACE FUNCTION public.update_presence_heartbeat(
    p_is_online boolean DEFAULT true,
    p_now_playing_title text DEFAULT NULL,
    p_now_playing_artist text DEFAULT NULL
)
RETURNS void
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = ''
AS $$
DECLARE
    v_user uuid := (SELECT auth.uid());
    v_title text := NULLIF(left(btrim(COALESCE(p_now_playing_title, '')), 120), '');
    v_artist text := NULLIF(left(btrim(COALESCE(p_now_playing_artist, '')), 120), '');
BEGIN
    IF v_user IS NULL THEN RETURN; END IF;
    UPDATE public.profiles
    SET is_online = COALESCE(p_is_online, true),
        last_seen_at = timezone('utc', now()),
        now_playing_title = CASE WHEN COALESCE(p_is_online, true) THEN v_title ELSE NULL END,
        now_playing_artist = CASE WHEN COALESCE(p_is_online, true) AND v_title IS NOT NULL THEN v_artist ELSE NULL END,
        now_playing_updated_at = CASE WHEN COALESCE(p_is_online, true) AND v_title IS NOT NULL THEN timezone('utc', now()) ELSE now_playing_updated_at END,
        updated_at = timezone('utc', now())
    WHERE id = v_user;
END;
$$;

REVOKE ALL ON FUNCTION public.update_presence_heartbeat(boolean, text, text) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.update_presence_heartbeat(boolean, text, text) TO authenticated;

DROP FUNCTION IF EXISTS public.list_friends();

CREATE OR REPLACE FUNCTION public.list_friends()
RETURNS TABLE(
    friend_user_id uuid,
    username text,
    is_online boolean,
    last_seen_at timestamptz,
    conversation_id uuid,
    unread_count integer,
    last_message_preview text,
    last_message_at timestamptz,
    now_playing_title text,
    now_playing_artist text,
    now_playing_updated_at timestamptz
)
LANGUAGE sql
STABLE
SECURITY DEFINER
SET search_path = ''
AS $$
    SELECT p.id AS friend_user_id,
        p.username,
        (p.is_online AND p.last_seen_at >= timezone('utc', now()) - interval '90 seconds') AS is_online,
        p.last_seen_at,
        c.id AS conversation_id,
        COALESCE((
            SELECT count(*)::integer FROM public.direct_messages m
            WHERE m.conversation_id = c.id AND m.sender_id <> (SELECT auth.uid()) AND m.read_at IS NULL
        ), 0) AS unread_count,
        c.last_message_preview,
        c.last_message_at,
        CASE
            WHEN p.is_online
                AND p.now_playing_updated_at >= timezone('utc', now()) - interval '15 minutes'
            THEN p.now_playing_title
            ELSE NULL
        END AS now_playing_title,
        CASE
            WHEN p.is_online
                AND p.now_playing_updated_at >= timezone('utc', now()) - interval '15 minutes'
            THEN p.now_playing_artist
            ELSE NULL
        END AS now_playing_artist,
        p.now_playing_updated_at
    FROM public.friendships f
    JOIN public.profiles p ON p.id = CASE WHEN f.user_low_id = (SELECT auth.uid()) THEN f.user_high_id ELSE f.user_low_id END
    LEFT JOIN public.direct_conversations c ON c.user_low_id = f.user_low_id AND c.user_high_id = f.user_high_id
    WHERE f.user_low_id = (SELECT auth.uid()) OR f.user_high_id = (SELECT auth.uid())
    ORDER BY COALESCE(c.last_message_at, f.created_at) DESC, p.username ASC;
$$;

REVOKE ALL ON FUNCTION public.list_friends() FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.list_friends() TO authenticated;
