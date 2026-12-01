-- Spoopify Social, Usernames, Friends, Direct Messaging, and Jam Chat Schema & RPCs
-- Target project: stbvqjxihectfrtaenyo (PostgreSQL 17 + Supabase Realtime + Strict RLS)

-- ============================================================================
-- 1. PROFILES (Unique Normalized Usernames + Reliable Presence)
-- ============================================================================

CREATE TABLE IF NOT EXISTS public.profiles (
    id uuid PRIMARY KEY REFERENCES auth.users(id) ON DELETE CASCADE,
    username text NOT NULL UNIQUE,
    is_online boolean NOT NULL DEFAULT false,
    last_seen_at timestamptz NOT NULL DEFAULT timezone('utc', now()),
    created_at timestamptz NOT NULL DEFAULT timezone('utc', now()),
    updated_at timestamptz NOT NULL DEFAULT timezone('utc', now()),
    CONSTRAINT profiles_username_format CHECK (username ~ '^[a-z0-9_]{3,24}$')
);

CREATE INDEX IF NOT EXISTS idx_profiles_username_pattern
    ON public.profiles USING btree (username text_pattern_ops);

CREATE OR REPLACE FUNCTION public.are_friends(p_user_a uuid, p_user_b uuid)
RETURNS boolean
LANGUAGE sql
STABLE
SECURITY DEFINER
SET search_path = ''
AS $$
    SELECT CASE
        WHEN p_user_a IS NULL OR p_user_b IS NULL OR p_user_a = p_user_b THEN false
        ELSE EXISTS (
            SELECT 1
            FROM public.friendships f
            WHERE f.user_low_id = least(p_user_a, p_user_b)
              AND f.user_high_id = greatest(p_user_a, p_user_b)
        )
    END;
$$;

CREATE OR REPLACE FUNCTION public.shares_jam_room(p_user_a uuid, p_user_b uuid)
RETURNS boolean
LANGUAGE sql
STABLE
SECURITY DEFINER
SET search_path = ''
AS $$
    SELECT CASE
        WHEN p_user_a IS NULL OR p_user_b IS NULL THEN false
        ELSE EXISTS (
            SELECT 1
            FROM public.jam_participants a
            JOIN public.jam_participants b ON a.room_id = b.room_id
            WHERE a.user_id = p_user_a
              AND b.user_id = p_user_b
        )
    END;
$$;

ALTER TABLE public.profiles ENABLE ROW LEVEL SECURITY;

DROP POLICY IF EXISTS "Users can view relevant profiles" ON public.profiles;
CREATE POLICY "Users can view relevant profiles"
    ON public.profiles
    FOR SELECT
    TO authenticated
    USING (
        id = (SELECT auth.uid())
        OR public.are_friends((SELECT auth.uid()), id)
        OR public.shares_jam_room((SELECT auth.uid()), id)
    );

DROP POLICY IF EXISTS "Users can insert own profile" ON public.profiles;
CREATE POLICY "Users can insert own profile"
    ON public.profiles
    FOR INSERT
    TO authenticated
    WITH CHECK (id = (SELECT auth.uid()));

DROP POLICY IF EXISTS "Users can update own profile" ON public.profiles;
CREATE POLICY "Users can update own profile"
    ON public.profiles
    FOR UPDATE
    TO authenticated
    USING (id = (SELECT auth.uid()))
    WITH CHECK (id = (SELECT auth.uid()));

REVOKE ALL ON FUNCTION public.are_friends(uuid, uuid) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.are_friends(uuid, uuid) TO authenticated;
REVOKE ALL ON FUNCTION public.shares_jam_room(uuid, uuid) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.shares_jam_room(uuid, uuid) TO authenticated;

-- Sync validated username metadata when auth user signs up (optional metadata.username)
CREATE OR REPLACE FUNCTION public.handle_auth_user_username_sync()
RETURNS trigger
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = ''
AS $$
DECLARE
    v_raw text;
    v_norm text;
BEGIN
    v_raw := COALESCE(NEW.raw_user_meta_data ->> 'username', '');
    v_norm := lower(btrim(v_raw));
    IF v_norm ~ '^[a-z0-9_]{3,24}$' THEN
        INSERT INTO public.profiles (id, username, is_online, last_seen_at)
        VALUES (NEW.id, v_norm, false, timezone('utc', now()))
        ON CONFLICT (id) DO NOTHING;
    END IF;
    RETURN NEW;
EXCEPTION
    WHEN unique_violation THEN
        -- Leave username unset cleanly if a rare race claimed it simultaneously; app prompts setup.
        RETURN NEW;
END;
$$;

DROP TRIGGER IF EXISTS on_auth_user_username_sync ON auth.users;
CREATE TRIGGER on_auth_user_username_sync
    AFTER INSERT OR UPDATE OF raw_user_meta_data ON auth.users
    FOR EACH ROW
    EXECUTE FUNCTION public.handle_auth_user_username_sync();

-- Profile & Username RPCs
CREATE OR REPLACE FUNCTION public.get_my_profile()
RETURNS TABLE(
    id uuid,
    username text,
    is_online boolean,
    last_seen_at timestamptz
)
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = ''
AS $$
DECLARE
    v_user uuid := (SELECT auth.uid());
    v_prof public.profiles%ROWTYPE;
    v_meta_username text;
BEGIN
    IF v_user IS NULL THEN
        RAISE EXCEPTION 'Authentication required';
    END IF;

    SELECT * INTO v_prof FROM public.profiles p WHERE p.id = v_user;
    IF NOT FOUND THEN
        SELECT lower(btrim(COALESCE(u.raw_user_meta_data ->> 'username', '')))
        INTO v_meta_username
        FROM auth.users u
        WHERE u.id = v_user;

        IF v_meta_username ~ '^[a-z0-9_]{3,24}$' THEN
            BEGIN
                INSERT INTO public.profiles (id, username, is_online, last_seen_at)
                VALUES (v_user, v_meta_username, true, timezone('utc', now()))
                RETURNING * INTO v_prof;
            EXCEPTION WHEN unique_violation THEN
                RETURN;
            END;
        ELSE
            RETURN;
        END IF;
    END IF;

    RETURN QUERY SELECT v_prof.id, v_prof.username, v_prof.is_online, v_prof.last_seen_at;
END;
$$;

CREATE OR REPLACE FUNCTION public.check_username_available(p_username text)
RETURNS boolean
LANGUAGE plpgsql
STABLE
SECURITY DEFINER
SET search_path = ''
AS $$
DECLARE
    v_user uuid := (SELECT auth.uid());
    v_norm text := lower(btrim(COALESCE(p_username, '')));
BEGIN
    IF v_user IS NULL THEN
        RAISE EXCEPTION 'Authentication required';
    END IF;
    IF v_norm !~ '^[a-z0-9_]{3,24}$' THEN
        RETURN false;
    END IF;
    RETURN NOT EXISTS (
        SELECT 1
        FROM public.profiles p
        WHERE p.username = v_norm
          AND p.id <> v_user
    );
END;
$$;

CREATE OR REPLACE FUNCTION public.set_my_username(p_username text)
RETURNS TABLE(
    id uuid,
    username text,
    is_online boolean,
    last_seen_at timestamptz
)
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = ''
AS $$
#variable_conflict use_column
DECLARE
    v_user uuid := (SELECT auth.uid());
    v_norm text := lower(btrim(COALESCE(p_username, '')));
    v_prof public.profiles%ROWTYPE;
BEGIN
    IF v_user IS NULL THEN
        RAISE EXCEPTION 'Authentication required';
    END IF;

    IF v_norm !~ '^[a-z0-9_]{3,24}$' THEN
        RAISE EXCEPTION 'Username must be 3-24 characters using only lowercase letters, numbers, or underscores';
    END IF;

    IF EXISTS (SELECT 1 FROM public.profiles p WHERE p.username = v_norm AND p.id <> v_user) THEN
        RAISE EXCEPTION 'Username @% is already taken', v_norm;
    END IF;

    INSERT INTO public.profiles (id, username, is_online, last_seen_at, updated_at)
    VALUES (v_user, v_norm, true, timezone('utc', now()), timezone('utc', now()))
    ON CONFLICT ON CONSTRAINT profiles_pkey DO UPDATE
    SET username = EXCLUDED.username,
        is_online = true,
        last_seen_at = timezone('utc', now()),
        updated_at = timezone('utc', now())
    RETURNING * INTO v_prof;

    -- Keep active Jam participant labels and Jam queue author tags aligned with username
    UPDATE public.jam_participants
    SET display_name = v_prof.username
    WHERE user_id = v_user;

    RETURN QUERY SELECT v_prof.id, v_prof.username, v_prof.is_online, v_prof.last_seen_at;
END;
$$;

CREATE OR REPLACE FUNCTION public.update_presence_heartbeat(p_is_online boolean DEFAULT true)
RETURNS void
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = ''
AS $$
DECLARE
    v_user uuid := (SELECT auth.uid());
BEGIN
    IF v_user IS NULL THEN
        RETURN;
    END IF;
    UPDATE public.profiles
    SET is_online = COALESCE(p_is_online, true),
        last_seen_at = timezone('utc', now()),
        updated_at = timezone('utc', now())
    WHERE id = v_user;
END;
$$;

CREATE OR REPLACE FUNCTION public.search_users_by_username(p_query text)
RETURNS TABLE(
    user_id uuid,
    username text,
    is_online boolean,
    last_seen_at timestamptz,
    is_friend boolean,
    outgoing_pending boolean,
    incoming_pending boolean
)
LANGUAGE plpgsql
STABLE
SECURITY DEFINER
SET search_path = ''
AS $$
DECLARE
    v_user uuid := (SELECT auth.uid());
    v_clean text := lower(btrim(replace(COALESCE(p_query, ''), '@', '')));
BEGIN
    IF v_user IS NULL THEN
        RAISE EXCEPTION 'Authentication required';
    END IF;
    IF length(v_clean) < 2 THEN
        RETURN;
    END IF;

    RETURN QUERY
    SELECT
        p.id AS user_id,
        p.username,
        (p.is_online AND p.last_seen_at >= timezone('utc', now()) - interval '90 seconds') AS is_online,
        p.last_seen_at,
        public.are_friends(v_user, p.id) AS is_friend,
        EXISTS (
            SELECT 1 FROM public.friend_requests r
            WHERE r.sender_id = v_user AND r.receiver_id = p.id AND r.status = 'pending'
        ) AS outgoing_pending,
        EXISTS (
            SELECT 1 FROM public.friend_requests r
            WHERE r.sender_id = p.id AND r.receiver_id = v_user AND r.status = 'pending'
        ) AS incoming_pending
    FROM public.profiles p
    WHERE p.id <> v_user
      AND p.username LIKE (replace(replace(replace(v_clean, '\', '\\'), '%', '\%'), '_', '\_') || '%') ESCAPE '\'
    ORDER BY (p.username = v_clean) DESC, p.username ASC
    LIMIT 20;
END;
$$;

REVOKE ALL ON FUNCTION public.get_my_profile() FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.get_my_profile() TO authenticated;
REVOKE ALL ON FUNCTION public.check_username_available(text) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.check_username_available(text) TO authenticated;
REVOKE ALL ON FUNCTION public.set_my_username(text) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.set_my_username(text) TO authenticated;
REVOKE ALL ON FUNCTION public.update_presence_heartbeat(boolean) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.update_presence_heartbeat(boolean) TO authenticated;
REVOKE ALL ON FUNCTION public.search_users_by_username(text) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.search_users_by_username(text) TO authenticated;


-- ============================================================================
-- 2. FRIENDS & FRIEND REQUESTS
-- ============================================================================

CREATE TABLE IF NOT EXISTS public.friend_requests (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    sender_id uuid NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
    receiver_id uuid NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
    status text NOT NULL DEFAULT 'pending' CHECK (status IN ('pending', 'accepted', 'rejected', 'cancelled')),
    created_at timestamptz NOT NULL DEFAULT timezone('utc', now()),
    responded_at timestamptz,
    CONSTRAINT friend_requests_no_self CHECK (sender_id <> receiver_id)
);

CREATE UNIQUE INDEX IF NOT EXISTS idx_friend_requests_unique_pending_pair
    ON public.friend_requests (least(sender_id, receiver_id), greatest(sender_id, receiver_id))
    WHERE (status = 'pending');

CREATE INDEX IF NOT EXISTS idx_friend_requests_receiver_pending
    ON public.friend_requests (receiver_id, created_at DESC)
    WHERE (status = 'pending');

CREATE INDEX IF NOT EXISTS idx_friend_requests_sender_pending
    ON public.friend_requests (sender_id, created_at DESC)
    WHERE (status = 'pending');

CREATE TABLE IF NOT EXISTS public.friendships (
    user_low_id uuid NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
    user_high_id uuid NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
    created_at timestamptz NOT NULL DEFAULT timezone('utc', now()),
    PRIMARY KEY (user_low_id, user_high_id),
    CONSTRAINT friendships_canonical_order CHECK (user_low_id < user_high_id)
);

CREATE INDEX IF NOT EXISTS idx_friendships_high_low
    ON public.friendships (user_high_id, user_low_id);

ALTER TABLE public.friend_requests ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.friendships ENABLE ROW LEVEL SECURITY;

DROP POLICY IF EXISTS "Participants can view own friend requests" ON public.friend_requests;
CREATE POLICY "Participants can view own friend requests"
    ON public.friend_requests
    FOR SELECT
    TO authenticated
    USING (
        sender_id = (SELECT auth.uid())
        OR receiver_id = (SELECT auth.uid())
    );

DROP POLICY IF EXISTS "Block direct client inserts on friend requests" ON public.friend_requests;
CREATE POLICY "Block direct client inserts on friend requests"
    ON public.friend_requests FOR INSERT TO authenticated WITH CHECK (false);

DROP POLICY IF EXISTS "Block direct client updates on friend requests" ON public.friend_requests;
CREATE POLICY "Block direct client updates on friend requests"
    ON public.friend_requests FOR UPDATE TO authenticated USING (false) WITH CHECK (false);

DROP POLICY IF EXISTS "Block direct client deletes on friend requests" ON public.friend_requests;
CREATE POLICY "Block direct client deletes on friend requests"
    ON public.friend_requests FOR DELETE TO authenticated USING (false);

DROP POLICY IF EXISTS "Users can view own friendships" ON public.friendships;
CREATE POLICY "Users can view own friendships"
    ON public.friendships
    FOR SELECT
    TO authenticated
    USING (
        user_low_id = (SELECT auth.uid())
        OR user_high_id = (SELECT auth.uid())
    );

DROP POLICY IF EXISTS "Block direct client mutations on friendships" ON public.friendships;
CREATE POLICY "Block direct client inserts on friendships"
    ON public.friendships FOR INSERT TO authenticated WITH CHECK (false);
CREATE POLICY "Block direct client updates on friendships"
    ON public.friendships FOR UPDATE TO authenticated USING (false) WITH CHECK (false);
CREATE POLICY "Block direct client deletes on friendships"
    ON public.friendships FOR DELETE TO authenticated USING (false);

CREATE OR REPLACE FUNCTION public.send_friend_request(p_target_username text)
RETURNS TABLE(
    request_id uuid,
    status text,
    target_user_id uuid,
    target_username text
)
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = ''
AS $$
DECLARE
    v_user uuid := (SELECT auth.uid());
    v_norm text := lower(btrim(replace(COALESCE(p_target_username, ''), '@', '')));
    v_target public.profiles%ROWTYPE;
    v_reverse public.friend_requests%ROWTYPE;
    v_req_id uuid;
    v_low uuid;
    v_high uuid;
BEGIN
    IF v_user IS NULL THEN
        RAISE EXCEPTION 'Authentication required';
    END IF;

    IF NOT EXISTS (SELECT 1 FROM public.profiles p WHERE p.id = v_user) THEN
        RAISE EXCEPTION 'Set a Spoopify username before adding friends';
    END IF;

    IF v_norm !~ '^[a-z0-9_]{3,24}$' THEN
        RAISE EXCEPTION 'Enter a valid username';
    END IF;

    SELECT * INTO v_target FROM public.profiles p WHERE p.username = v_norm;
    IF NOT FOUND THEN
        RAISE EXCEPTION 'No Spoopify user found with username @%', v_norm;
    END IF;

    IF v_target.id = v_user THEN
        RAISE EXCEPTION 'You cannot send a friend request to yourself';
    END IF;

    IF public.are_friends(v_user, v_target.id) THEN
        RAISE EXCEPTION 'You are already friends with @%', v_target.username;
    END IF;

    -- Auto-accept if target already sent a pending request to caller
    SELECT * INTO v_reverse
    FROM public.friend_requests r
    WHERE r.sender_id = v_target.id
      AND r.receiver_id = v_user
      AND r.status = 'pending'
    FOR UPDATE;

    IF FOUND THEN
        UPDATE public.friend_requests
        SET status = 'accepted',
            responded_at = timezone('utc', now())
        WHERE id = v_reverse.id;

        v_low := least(v_user, v_target.id);
        v_high := greatest(v_user, v_target.id);
        INSERT INTO public.friendships (user_low_id, user_high_id)
        VALUES (v_low, v_high)
        ON CONFLICT DO NOTHING;

        RETURN QUERY SELECT v_reverse.id, 'accepted'::text, v_target.id, v_target.username;
        RETURN;
    END IF;

    IF EXISTS (
        SELECT 1 FROM public.friend_requests r
        WHERE r.sender_id = v_user AND r.receiver_id = v_target.id AND r.status = 'pending'
    ) THEN
        RAISE EXCEPTION 'Friend request already sent to @%', v_target.username;
    END IF;

    INSERT INTO public.friend_requests (sender_id, receiver_id, status)
    VALUES (v_user, v_target.id, 'pending')
    RETURNING id INTO v_req_id;

    RETURN QUERY SELECT v_req_id, 'pending'::text, v_target.id, v_target.username;
END;
$$;

CREATE OR REPLACE FUNCTION public.respond_friend_request(p_request_id uuid, p_accept boolean)
RETURNS text
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = ''
AS $$
DECLARE
    v_user uuid := (SELECT auth.uid());
    v_req public.friend_requests%ROWTYPE;
    v_new_status text;
    v_low uuid;
    v_high uuid;
BEGIN
    IF v_user IS NULL THEN
        RAISE EXCEPTION 'Authentication required';
    END IF;

    SELECT * INTO v_req
    FROM public.friend_requests r
    WHERE r.id = p_request_id
    FOR UPDATE;

    IF NOT FOUND OR v_req.receiver_id <> v_user THEN
        RAISE EXCEPTION 'Friend request not found';
    END IF;

    IF v_req.status <> 'pending' THEN
        RAISE EXCEPTION 'Friend request was already handled';
    END IF;

    v_new_status := CASE WHEN COALESCE(p_accept, false) THEN 'accepted' ELSE 'rejected' END;

    UPDATE public.friend_requests
    SET status = v_new_status,
        responded_at = timezone('utc', now())
    WHERE id = v_req.id;

    IF v_new_status = 'accepted' THEN
        v_low := least(v_req.sender_id, v_req.receiver_id);
        v_high := greatest(v_req.sender_id, v_req.receiver_id);
        INSERT INTO public.friendships (user_low_id, user_high_id)
        VALUES (v_low, v_high)
        ON CONFLICT DO NOTHING;
    END IF;

    RETURN v_new_status;
END;
$$;

CREATE OR REPLACE FUNCTION public.cancel_friend_request(p_request_id uuid)
RETURNS void
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = ''
AS $$
DECLARE
    v_user uuid := (SELECT auth.uid());
    v_req public.friend_requests%ROWTYPE;
BEGIN
    IF v_user IS NULL THEN
        RAISE EXCEPTION 'Authentication required';
    END IF;

    SELECT * INTO v_req
    FROM public.friend_requests r
    WHERE r.id = p_request_id
    FOR UPDATE;

    IF NOT FOUND OR v_req.sender_id <> v_user OR v_req.status <> 'pending' THEN
        RAISE EXCEPTION 'Outgoing pending request not found';
    END IF;

    UPDATE public.friend_requests
    SET status = 'cancelled',
        responded_at = timezone('utc', now())
    WHERE id = v_req.id;
END;
$$;

CREATE OR REPLACE FUNCTION public.remove_friend(p_friend_user_id uuid)
RETURNS void
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = ''
AS $$
DECLARE
    v_user uuid := (SELECT auth.uid());
    v_low uuid := least(v_user, p_friend_user_id);
    v_high uuid := greatest(v_user, p_friend_user_id);
BEGIN
    IF v_user IS NULL THEN
        RAISE EXCEPTION 'Authentication required';
    END IF;
    IF p_friend_user_id IS NULL OR p_friend_user_id = v_user THEN
        RETURN;
    END IF;

    DELETE FROM public.friendships
    WHERE user_low_id = v_low AND user_high_id = v_high;
END;
$$;

CREATE OR REPLACE FUNCTION public.list_friend_requests()
RETURNS TABLE(
    id uuid,
    sender_id uuid,
    receiver_id uuid,
    direction text,
    counterparty_user_id uuid,
    counterparty_username text,
    status text,
    created_at timestamptz
)
LANGUAGE sql
STABLE
SECURITY DEFINER
SET search_path = ''
AS $$
    SELECT
        r.id,
        r.sender_id,
        r.receiver_id,
        CASE WHEN r.receiver_id = (SELECT auth.uid()) THEN 'incoming' ELSE 'outgoing' END AS direction,
        CASE WHEN r.receiver_id = (SELECT auth.uid()) THEN r.sender_id ELSE r.receiver_id END AS counterparty_user_id,
        p.username AS counterparty_username,
        r.status,
        r.created_at
    FROM public.friend_requests r
    JOIN public.profiles p
      ON p.id = CASE WHEN r.receiver_id = (SELECT auth.uid()) THEN r.sender_id ELSE r.receiver_id END
    WHERE r.status = 'pending'
      AND (r.sender_id = (SELECT auth.uid()) OR r.receiver_id = (SELECT auth.uid()))
    ORDER BY r.created_at DESC;
$$;

REVOKE ALL ON FUNCTION public.send_friend_request(text) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.send_friend_request(text) TO authenticated;
REVOKE ALL ON FUNCTION public.respond_friend_request(uuid, boolean) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.respond_friend_request(uuid, boolean) TO authenticated;
REVOKE ALL ON FUNCTION public.cancel_friend_request(uuid) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.cancel_friend_request(uuid) TO authenticated;
REVOKE ALL ON FUNCTION public.remove_friend(uuid) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.remove_friend(uuid) TO authenticated;
REVOKE ALL ON FUNCTION public.list_friend_requests() FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.list_friend_requests() TO authenticated;


-- ============================================================================
-- 3. DIRECT CONVERSATIONS & 1-TO-1 FRIEND CHAT
-- ============================================================================

CREATE TABLE IF NOT EXISTS public.direct_conversations (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    user_low_id uuid NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
    user_high_id uuid NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
    created_at timestamptz NOT NULL DEFAULT timezone('utc', now()),
    last_message_at timestamptz,
    last_message_preview text,
    last_sender_id uuid,
    CONSTRAINT direct_conversations_pair_unique UNIQUE (user_low_id, user_high_id),
    CONSTRAINT direct_conversations_canonical_order CHECK (user_low_id < user_high_id)
);

CREATE INDEX IF NOT EXISTS idx_direct_conversations_high
    ON public.direct_conversations (user_high_id, user_low_id);

CREATE TABLE IF NOT EXISTS public.direct_messages (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    conversation_id uuid NOT NULL REFERENCES public.direct_conversations(id) ON DELETE CASCADE,
    sender_id uuid NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
    sender_username text NOT NULL,
    body text NOT NULL CHECK (char_length(btrim(body)) BETWEEN 1 AND 1000),
    created_at timestamptz NOT NULL DEFAULT timezone('utc', now()),
    read_at timestamptz
);

CREATE INDEX IF NOT EXISTS idx_direct_messages_conv_created
    ON public.direct_messages (conversation_id, created_at DESC);

CREATE INDEX IF NOT EXISTS idx_direct_messages_unread
    ON public.direct_messages (conversation_id, sender_id)
    WHERE (read_at IS NULL);

ALTER TABLE public.direct_conversations ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.direct_messages ENABLE ROW LEVEL SECURITY;

DROP POLICY IF EXISTS "Participants can view conversations" ON public.direct_conversations;
CREATE POLICY "Participants can view conversations"
    ON public.direct_conversations
    FOR SELECT
    TO authenticated
    USING (
        user_low_id = (SELECT auth.uid())
        OR user_high_id = (SELECT auth.uid())
    );

DROP POLICY IF EXISTS "Block direct mutations on conversations" ON public.direct_conversations;
CREATE POLICY "Block direct inserts on conversations"
    ON public.direct_conversations FOR INSERT TO authenticated WITH CHECK (false);
CREATE POLICY "Block direct updates on conversations"
    ON public.direct_conversations FOR UPDATE TO authenticated USING (false) WITH CHECK (false);
CREATE POLICY "Block direct deletes on conversations"
    ON public.direct_conversations FOR DELETE TO authenticated USING (false);

DROP POLICY IF EXISTS "Participants can view direct messages" ON public.direct_messages;
CREATE POLICY "Participants can view direct messages"
    ON public.direct_messages
    FOR SELECT
    TO authenticated
    USING (
        EXISTS (
            SELECT 1 FROM public.direct_conversations c
            WHERE c.id = direct_messages.conversation_id
              AND (c.user_low_id = (SELECT auth.uid()) OR c.user_high_id = (SELECT auth.uid()))
        )
    );

DROP POLICY IF EXISTS "Block direct inserts updates deletes on direct messages" ON public.direct_messages;
CREATE POLICY "Block direct inserts updates deletes on direct messages"
    ON public.direct_messages FOR INSERT TO authenticated WITH CHECK (false);
DROP POLICY IF EXISTS "Block direct updates on direct messages" ON public.direct_messages;
CREATE POLICY "Block direct updates on direct messages"
    ON public.direct_messages FOR UPDATE TO authenticated USING (false) WITH CHECK (false);
DROP POLICY IF EXISTS "Block direct deletes on direct messages" ON public.direct_messages;
CREATE POLICY "Block direct deletes on direct messages"
    ON public.direct_messages FOR DELETE TO authenticated USING (false);

CREATE OR REPLACE FUNCTION public.list_friends()
RETURNS TABLE(
    friend_user_id uuid,
    username text,
    is_online boolean,
    last_seen_at timestamptz,
    conversation_id uuid,
    unread_count integer,
    last_message_preview text,
    last_message_at timestamptz
)
LANGUAGE sql
STABLE
SECURITY DEFINER
SET search_path = ''
AS $$
    SELECT
        p.id AS friend_user_id,
        p.username,
        (p.is_online AND p.last_seen_at >= timezone('utc', now()) - interval '90 seconds') AS is_online,
        p.last_seen_at,
        c.id AS conversation_id,
        COALESCE((
            SELECT count(*)::integer
            FROM public.direct_messages m
            WHERE m.conversation_id = c.id
              AND m.sender_id <> (SELECT auth.uid())
              AND m.read_at IS NULL
        ), 0) AS unread_count,
        c.last_message_preview,
        c.last_message_at
    FROM public.friendships f
    JOIN public.profiles p
      ON p.id = CASE WHEN f.user_low_id = (SELECT auth.uid()) THEN f.user_high_id ELSE f.user_low_id END
    LEFT JOIN public.direct_conversations c
      ON c.user_low_id = f.user_low_id AND c.user_high_id = f.user_high_id
    WHERE f.user_low_id = (SELECT auth.uid()) OR f.user_high_id = (SELECT auth.uid())
    ORDER BY COALESCE(c.last_message_at, f.created_at) DESC, p.username ASC;
$$;

CREATE OR REPLACE FUNCTION public.get_or_create_conversation(p_friend_user_id uuid)
RETURNS TABLE(
    conversation_id uuid,
    friend_user_id uuid,
    friend_username text
)
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = ''
AS $$
DECLARE
    v_user uuid := (SELECT auth.uid());
    v_low uuid;
    v_high uuid;
    v_conv_id uuid;
    v_friend_username text;
BEGIN
    IF v_user IS NULL THEN
        RAISE EXCEPTION 'Authentication required';
    END IF;
    IF NOT public.are_friends(v_user, p_friend_user_id) THEN
        RAISE EXCEPTION 'You can only message accepted friends';
    END IF;

    SELECT p.username INTO v_friend_username FROM public.profiles p WHERE p.id = p_friend_user_id;
    IF v_friend_username IS NULL THEN
        RAISE EXCEPTION 'Friend profile not found';
    END IF;

    v_low := least(v_user, p_friend_user_id);
    v_high := greatest(v_user, p_friend_user_id);

    INSERT INTO public.direct_conversations (user_low_id, user_high_id)
    VALUES (v_low, v_high)
    ON CONFLICT ON CONSTRAINT direct_conversations_pair_unique DO NOTHING;

    SELECT c.id INTO v_conv_id
    FROM public.direct_conversations c
    WHERE c.user_low_id = v_low AND c.user_high_id = v_high;

    RETURN QUERY SELECT v_conv_id, p_friend_user_id, v_friend_username;
END;
$$;

CREATE OR REPLACE FUNCTION public.send_direct_message(p_conversation_id uuid, p_body text)
RETURNS public.direct_messages
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = ''
AS $$
DECLARE
    v_user uuid := (SELECT auth.uid());
    v_conv public.direct_conversations%ROWTYPE;
    v_other uuid;
    v_sender_username text;
    v_clean text := btrim(COALESCE(p_body, ''));
    v_msg public.direct_messages%ROWTYPE;
BEGIN
    IF v_user IS NULL THEN
        RAISE EXCEPTION 'Authentication required';
    END IF;
    IF char_length(v_clean) < 1 OR char_length(v_clean) > 1000 THEN
        RAISE EXCEPTION 'Message must be between 1 and 1000 characters';
    END IF;

    SELECT * INTO v_conv
    FROM public.direct_conversations c
    WHERE c.id = p_conversation_id
    FOR UPDATE;

    IF NOT FOUND OR (v_conv.user_low_id <> v_user AND v_conv.user_high_id <> v_user) THEN
        RAISE EXCEPTION 'Conversation not found';
    END IF;

    v_other := CASE WHEN v_conv.user_low_id = v_user THEN v_conv.user_high_id ELSE v_conv.user_low_id END;
    IF NOT public.are_friends(v_user, v_other) THEN
        RAISE EXCEPTION 'You can only send messages to friends';
    END IF;

    SELECT p.username INTO v_sender_username FROM public.profiles p WHERE p.id = v_user;
    IF v_sender_username IS NULL THEN
        RAISE EXCEPTION 'Set your Spoopify username before sending messages';
    END IF;

    INSERT INTO public.direct_messages (conversation_id, sender_id, sender_username, body)
    VALUES (v_conv.id, v_user, v_sender_username, v_clean)
    RETURNING * INTO v_msg;

    UPDATE public.direct_conversations
    SET last_message_at = v_msg.created_at,
        last_message_preview = left(v_clean, 120),
        last_sender_id = v_user
    WHERE id = v_conv.id;

    RETURN v_msg;
END;
$$;

CREATE OR REPLACE FUNCTION public.mark_conversation_read(p_conversation_id uuid)
RETURNS integer
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = ''
AS $$
DECLARE
    v_user uuid := (SELECT auth.uid());
    v_updated integer;
BEGIN
    IF v_user IS NULL THEN
        RETURN 0;
    END IF;
    IF NOT EXISTS (
        SELECT 1 FROM public.direct_conversations c
        WHERE c.id = p_conversation_id
          AND (c.user_low_id = v_user OR c.user_high_id = v_user)
    ) THEN
        RETURN 0;
    END IF;

    UPDATE public.direct_messages
    SET read_at = timezone('utc', now())
    WHERE conversation_id = p_conversation_id
      AND sender_id <> v_user
      AND read_at IS NULL;

    GET DIAGNOSTICS v_updated = ROW_COUNT;
    RETURN v_updated;
END;
$$;

REVOKE ALL ON FUNCTION public.list_friends() FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.list_friends() TO authenticated;
REVOKE ALL ON FUNCTION public.get_or_create_conversation(uuid) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.get_or_create_conversation(uuid) TO authenticated;
REVOKE ALL ON FUNCTION public.send_direct_message(uuid, text) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.send_direct_message(uuid, text) TO authenticated;
REVOKE ALL ON FUNCTION public.mark_conversation_read(uuid) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.mark_conversation_read(uuid) TO authenticated;


-- ============================================================================
-- 4. JAM PERSISTENT / REALTIME CHAT & USERNAME ENFORCEMENT IN JAM RPCS
-- ============================================================================

CREATE TABLE IF NOT EXISTS public.jam_messages (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    room_id uuid NOT NULL REFERENCES public.jam_rooms(id) ON DELETE CASCADE,
    sender_id uuid NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
    sender_username text NOT NULL,
    body text NOT NULL CHECK (char_length(btrim(body)) BETWEEN 1 AND 500),
    created_at timestamptz NOT NULL DEFAULT timezone('utc', now())
);

CREATE INDEX IF NOT EXISTS idx_jam_messages_room_created
    ON public.jam_messages (room_id, created_at ASC);

ALTER TABLE public.jam_messages ENABLE ROW LEVEL SECURITY;

DROP POLICY IF EXISTS "Jam members can view jam chat messages" ON public.jam_messages;
CREATE POLICY "Jam members can view jam chat messages"
    ON public.jam_messages
    FOR SELECT
    TO authenticated
    USING (public.is_jam_member(room_id));

DROP POLICY IF EXISTS "Block direct client writes on jam chat" ON public.jam_messages;
CREATE POLICY "Block direct client writes on jam chat"
    ON public.jam_messages FOR INSERT TO authenticated WITH CHECK (false);
DROP POLICY IF EXISTS "Block direct client updates on jam chat" ON public.jam_messages;
CREATE POLICY "Block direct client updates on jam chat"
    ON public.jam_messages FOR UPDATE TO authenticated USING (false) WITH CHECK (false);
DROP POLICY IF EXISTS "Block direct client deletes on jam chat" ON public.jam_messages;
CREATE POLICY "Block direct client deletes on jam chat"
    ON public.jam_messages FOR DELETE TO authenticated USING (false);

CREATE OR REPLACE FUNCTION public.send_jam_message(p_room_id uuid, p_body text)
RETURNS public.jam_messages
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = ''
AS $$
DECLARE
    v_user uuid := (SELECT auth.uid());
    v_username text;
    v_clean text := btrim(COALESCE(p_body, ''));
    v_msg public.jam_messages%ROWTYPE;
BEGIN
    IF v_user IS NULL THEN
        RAISE EXCEPTION 'Authentication required';
    END IF;
    IF NOT public.is_jam_member(p_room_id) THEN
        RAISE EXCEPTION 'Only Jam participants can send messages in this room';
    END IF;
    IF char_length(v_clean) < 1 OR char_length(v_clean) > 500 THEN
        RAISE EXCEPTION 'Chat message must be between 1 and 500 characters';
    END IF;

    SELECT p.username INTO v_username FROM public.profiles p WHERE p.id = v_user;
    IF v_username IS NULL THEN
        RAISE EXCEPTION 'Set your Spoopify username before chatting';
    END IF;

    INSERT INTO public.jam_messages (room_id, sender_id, sender_username, body)
    VALUES (p_room_id, v_user, v_username, v_clean)
    RETURNING * INTO v_msg;

    RETURN v_msg;
END;
$$;

REVOKE ALL ON FUNCTION public.send_jam_message(uuid, text) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.send_jam_message(uuid, text) TO authenticated;

-- Upgrade Jam RPCs to bind authoritative profiles.username (never display_name fallback)
CREATE OR REPLACE FUNCTION public.create_jam_room(
    p_is_private boolean DEFAULT true,
    p_max_participants integer DEFAULT 20,
    p_display_name text DEFAULT NULL,
    p_room_name text DEFAULT 'Spoopify Jam',
    p_passcode text DEFAULT NULL,
    p_allow_guest_add_queue boolean DEFAULT true,
    p_allow_guest_vote_skip boolean DEFAULT true,
    p_allow_guest_playback_control boolean DEFAULT false,
    p_skip_vote_threshold real DEFAULT 0.5
)
RETURNS TABLE(room_id uuid, room_code text)
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = ''
AS $$
#variable_conflict use_column
DECLARE
    v_user uuid := (SELECT auth.uid());
    v_room_id uuid;
    v_code text;
    v_username text;
    v_room_name text;
    v_passcode text;
    v_active_hosted integer;
    v_attempts integer := 0;
BEGIN
    IF v_user IS NULL THEN
        RAISE EXCEPTION 'Authentication required';
    END IF;

    SELECT p.username INTO v_username FROM public.profiles p WHERE p.id = v_user;
    IF v_username IS NULL THEN
        RAISE EXCEPTION 'Username required. Set your Spoopify username first.';
    END IF;

    IF p_max_participants < 2 OR p_max_participants > 100 THEN
        RAISE EXCEPTION 'Invalid participant limit (must be 2-100)';
    END IF;

    IF p_skip_vote_threshold < 0.1 OR p_skip_vote_threshold > 1.0 THEN
        RAISE EXCEPTION 'Invalid skip vote threshold';
    END IF;

    SELECT count(*) INTO v_active_hosted
    FROM public.jam_rooms r
    WHERE r.host_id = v_user;
    IF v_active_hosted >= 5 THEN
        RAISE EXCEPTION 'Maximum concurrent hosted rooms reached (5)';
    END IF;

    v_room_name := left(COALESCE(NULLIF(btrim(p_room_name), ''), 'Spoopify Jam'), 60);
    v_passcode := NULLIF(btrim(COALESCE(p_passcode, '')), '');

    LOOP
        v_attempts := v_attempts + 1;
        v_code := upper(substr(encode(extensions.gen_random_bytes(5), 'hex'), 1, 8));
        EXIT WHEN NOT EXISTS (SELECT 1 FROM public.jam_rooms r WHERE r.room_code = v_code);
        IF v_attempts > 10 THEN
            RAISE EXCEPTION 'Unable to allocate room code';
        END IF;
    END LOOP;

    INSERT INTO public.jam_rooms (
        room_code, host_id, is_private, max_participants,
        room_name, has_passcode, allow_guest_add_queue,
        allow_guest_vote_skip, allow_guest_playback_control, skip_vote_threshold
    )
    VALUES (
        v_code, v_user, COALESCE(p_is_private, true), p_max_participants,
        v_room_name, (v_passcode IS NOT NULL), COALESCE(p_allow_guest_add_queue, true),
        COALESCE(p_allow_guest_vote_skip, true), COALESCE(p_allow_guest_playback_control, false), p_skip_vote_threshold
    )
    RETURNING id INTO v_room_id;

    IF v_passcode IS NOT NULL THEN
        INSERT INTO private.jam_room_secrets (room_id, passcode_hash)
        VALUES (v_room_id, extensions.crypt(v_passcode, extensions.gen_salt('bf')));
    END IF;

    INSERT INTO public.jam_participants (
        room_id, user_id, display_name, is_host, is_online, last_seen_at
    )
    VALUES (
        v_room_id, v_user, v_username, true, true, clock_timestamp()
    );

    RETURN QUERY SELECT v_room_id, v_code;
END;
$$;

CREATE OR REPLACE FUNCTION public.join_jam_room(
    p_room_code text,
    p_display_name text DEFAULT NULL,
    p_passcode text DEFAULT NULL
)
RETURNS TABLE(room_id uuid, room_code text, host_id uuid)
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = ''
AS $$
#variable_conflict use_column
DECLARE
    v_user uuid := (SELECT auth.uid());
    v_room public.jam_rooms%ROWTYPE;
    v_secret private.jam_room_secrets%ROWTYPE;
    v_count integer;
    v_recent_fails integer;
    v_is_existing boolean;
    v_username text;
    v_code text;
BEGIN
    IF v_user IS NULL THEN
        RAISE EXCEPTION 'Authentication required';
    END IF;

    SELECT p.username INTO v_username FROM public.profiles p WHERE p.id = v_user;
    IF v_username IS NULL THEN
        RAISE EXCEPTION 'Username required. Set your Spoopify username first.';
    END IF;

    SELECT count(*) INTO v_recent_fails
    FROM private.jam_join_attempts a
    WHERE a.user_id = v_user
      AND a.attempted_at >= clock_timestamp() - interval '5 minutes';
    IF v_recent_fails >= 12 THEN
        RAISE EXCEPTION 'Too many failed join attempts. Try again shortly.';
    END IF;

    v_code := upper(btrim(COALESCE(p_room_code, '')));

    SELECT * INTO v_room
    FROM public.jam_rooms r
    WHERE r.room_code = v_code
    FOR UPDATE;

    IF NOT FOUND THEN
        INSERT INTO private.jam_join_attempts (user_id) VALUES (v_user);
        RAISE EXCEPTION 'Room not found';
    END IF;

    IF EXISTS (
        SELECT 1 FROM private.jam_bans b
        WHERE b.room_id = v_room.id AND b.user_id = v_user
    ) THEN
        RAISE EXCEPTION 'You were removed from this Jam';
    END IF;

    SELECT EXISTS (
        SELECT 1 FROM public.jam_participants p
        WHERE p.room_id = v_room.id AND p.user_id = v_user
    ) INTO v_is_existing;

    IF NOT v_is_existing AND v_room.host_id <> v_user THEN
        IF v_room.is_locked THEN
            RAISE EXCEPTION 'This Jam room is locked by the host';
        END IF;

        IF v_room.has_passcode THEN
            SELECT * INTO v_secret
            FROM private.jam_room_secrets s
            WHERE s.room_id = v_room.id;

            IF NOT FOUND OR p_passcode IS NULL OR extensions.crypt(p_passcode, v_secret.passcode_hash) <> v_secret.passcode_hash THEN
                INSERT INTO private.jam_join_attempts (user_id) VALUES (v_user);
                RAISE EXCEPTION 'Incorrect room passcode';
            END IF;
        END IF;

        SELECT count(*) INTO v_count
        FROM public.jam_participants p
        WHERE p.room_id = v_room.id;

        IF v_count >= v_room.max_participants THEN
            RAISE EXCEPTION 'Room is full';
        END IF;
    END IF;

    INSERT INTO public.jam_participants (
        room_id, user_id, display_name, is_host, is_online, last_seen_at
    )
    VALUES (
        v_room.id, v_user, v_username, (v_room.host_id = v_user), true, clock_timestamp()
    )
    ON CONFLICT ON CONSTRAINT jam_participants_room_id_user_id_key
    DO UPDATE SET
        display_name = EXCLUDED.display_name,
        is_host = (v_room.host_id = v_user),
        is_online = true,
        last_seen_at = clock_timestamp();

    RETURN QUERY SELECT v_room.id, v_room.room_code, v_room.host_id;
END;
$$;

CREATE OR REPLACE FUNCTION public.add_jam_queue_item(
    p_room_id uuid,
    p_track_data jsonb,
    p_added_by_name text DEFAULT NULL
)
RETURNS public.jam_queue
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = ''
AS $$
DECLARE
    v_user uuid := (SELECT auth.uid());
    v_room public.jam_rooms%ROWTYPE;
    v_member public.jam_participants%ROWTYPE;
    v_count integer;
    v_next_pos integer;
    v_item public.jam_queue%ROWTYPE;
    v_username text;
BEGIN
    IF v_user IS NULL THEN
        RAISE EXCEPTION 'Authentication required';
    END IF;

    SELECT * INTO v_room FROM public.jam_rooms WHERE id = p_room_id FOR UPDATE;
    IF NOT FOUND THEN
        RAISE EXCEPTION 'Room not found';
    END IF;

    SELECT * INTO v_member
    FROM public.jam_participants
    WHERE room_id = p_room_id AND user_id = v_user;
    IF NOT FOUND THEN
        RAISE EXCEPTION 'Join the Jam before adding songs';
    END IF;

    IF v_room.host_id <> v_user AND NOT v_room.allow_guest_add_queue THEN
        RAISE EXCEPTION 'Host has disabled guest queue additions';
    END IF;

    SELECT count(*) FILTER (WHERE NOT is_played), COALESCE(MAX(position), -1) + 1
    INTO v_count, v_next_pos
    FROM public.jam_queue
    WHERE room_id = p_room_id;

    IF v_count >= 100 THEN
        RAISE EXCEPTION 'Shared queue limit reached (100 tracks)';
    END IF;

    SELECT p.username INTO v_username FROM public.profiles p WHERE p.id = v_user;
    IF v_username IS NULL THEN
        RAISE EXCEPTION 'Username required. Set your Spoopify username first.';
    END IF;

    INSERT INTO public.jam_queue (room_id, track_data, added_by, added_by_name, position, is_played)
    VALUES (p_room_id, p_track_data, v_user, v_username, v_next_pos, false)
    RETURNING * INTO v_item;

    RETURN v_item;
END;
$$;

CREATE OR REPLACE FUNCTION public.list_public_jams()
RETURNS TABLE(
    id uuid,
    room_code text,
    room_name text,
    host_id uuid,
    host_name text,
    max_participants integer,
    participant_count integer,
    has_passcode boolean,
    is_locked boolean,
    current_track jsonb,
    is_playing boolean,
    updated_at timestamp with time zone
)
LANGUAGE sql
STABLE
SECURITY DEFINER
SET search_path = ''
AS $$
    SELECT
        r.id,
        r.room_code,
        r.room_name,
        r.host_id,
        COALESCE(prof.username, hp.display_name) AS host_name,
        r.max_participants,
        (SELECT count(*)::integer FROM public.jam_participants p WHERE p.room_id = r.id) AS participant_count,
        r.has_passcode,
        r.is_locked,
        r.current_track,
        r.is_playing,
        r.updated_at
    FROM public.jam_rooms r
    LEFT JOIN public.profiles prof ON prof.id = r.host_id
    LEFT JOIN public.jam_participants hp
        ON hp.room_id = r.id AND hp.user_id = r.host_id
    WHERE NOT r.is_private
      AND (SELECT auth.uid()) IS NOT NULL
    ORDER BY r.updated_at DESC
    LIMIT 30;
$$;

-- ============================================================================
-- 5. REALTIME REPLICA IDENTITY & PUBLICATION
-- ============================================================================

ALTER TABLE public.profiles REPLICA IDENTITY FULL;
ALTER TABLE public.friend_requests REPLICA IDENTITY FULL;
ALTER TABLE public.friendships REPLICA IDENTITY FULL;
ALTER TABLE public.direct_conversations REPLICA IDENTITY FULL;
ALTER TABLE public.direct_messages REPLICA IDENTITY FULL;
ALTER TABLE public.jam_messages REPLICA IDENTITY FULL;

DO $$
DECLARE
    t text;
BEGIN
    FOREACH t IN ARRAY ARRAY[
        'profiles',
        'friend_requests',
        'friendships',
        'direct_conversations',
        'direct_messages',
        'jam_messages'
    ]
    LOOP
        IF NOT EXISTS (
            SELECT 1
            FROM pg_publication_tables
            WHERE pubname = 'supabase_realtime'
              AND schemaname = 'public'
              AND tablename = t
        ) THEN
            EXECUTE format('ALTER PUBLICATION supabase_realtime ADD TABLE public.%I', t);
        END IF;
    END LOOP;
END $$;
