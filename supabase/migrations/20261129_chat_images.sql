-- Chat image storage bucket, policies, direct_messages.image_url column, and send_direct_message update

INSERT INTO storage.buckets (id, name, public, file_size_limit, allowed_mime_types)
VALUES (
    'chat-images',
    'chat-images',
    true,
    5242880,
    ARRAY['image/jpeg', 'image/png', 'image/webp', 'image/gif']
)
ON CONFLICT (id) DO UPDATE
SET public = true,
    file_size_limit = 5242880,
    allowed_mime_types = ARRAY['image/jpeg', 'image/png', 'image/webp', 'image/gif'];

DROP POLICY IF EXISTS "Chat images readable by all" ON storage.objects;
CREATE POLICY "Chat images readable by all"
    ON storage.objects FOR SELECT
    USING (bucket_id = 'chat-images');

DROP POLICY IF EXISTS "Users upload own chat images" ON storage.objects;
CREATE POLICY "Users upload own chat images"
    ON storage.objects FOR INSERT
    WITH CHECK (
        bucket_id = 'chat-images'
        AND auth.role() = 'authenticated'
        AND (storage.foldername(name))[1] = auth.uid()::text
    );

DROP POLICY IF EXISTS "Users delete own chat images" ON storage.objects;
CREATE POLICY "Users delete own chat images"
    ON storage.objects FOR DELETE
    USING (
        bucket_id = 'chat-images'
        AND auth.role() = 'authenticated'
        AND (storage.foldername(name))[1] = auth.uid()::text
    );

ALTER TABLE public.direct_messages
    ADD COLUMN IF NOT EXISTS image_url text;

DROP FUNCTION IF EXISTS public.send_direct_message(uuid, text);

CREATE OR REPLACE FUNCTION public.send_direct_message(
    p_conversation_id uuid,
    p_body text DEFAULT '',
    p_image_url text DEFAULT NULL
)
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
    v_img text := NULLIF(btrim(COALESCE(p_image_url, '')), '');
    v_preview text;
    v_msg public.direct_messages%ROWTYPE;
BEGIN
    IF v_user IS NULL THEN
        RAISE EXCEPTION 'Authentication required';
    END IF;
    IF v_img IS NOT NULL THEN
        IF char_length(v_img) > 1000 OR v_img !~* '^https://[a-z0-9.-]+/storage/v1/object/public/chat-images/' THEN
            RAISE EXCEPTION 'Invalid chat image URL';
        END IF;
    END IF;
    IF char_length(v_clean) > 1000 THEN
        RAISE EXCEPTION 'Message must be 1000 characters or fewer';
    END IF;
    IF char_length(v_clean) < 1 AND v_img IS NULL THEN
        RAISE EXCEPTION 'Message cannot be empty';
    END IF;

    SELECT * INTO v_conv FROM public.direct_conversations c WHERE c.id = p_conversation_id FOR UPDATE;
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

    INSERT INTO public.direct_messages (conversation_id, sender_id, sender_username, body, image_url)
    VALUES (v_conv.id, v_user, v_sender_username, v_clean, v_img)
    RETURNING * INTO v_msg;

    v_preview := CASE
        WHEN v_img IS NOT NULL AND char_length(v_clean) > 0 THEN 'Photo: ' || left(v_clean, 110)
        WHEN v_img IS NOT NULL THEN 'Sent a photo'
        ELSE left(v_clean, 120)
    END;

    UPDATE public.direct_conversations
    SET last_message_at = v_msg.created_at,
        last_message_preview = v_preview,
        last_sender_id = v_user
    WHERE id = v_conv.id;

    RETURN v_msg;
END;
$$;

REVOKE ALL ON FUNCTION public.send_direct_message(uuid, text, text) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.send_direct_message(uuid, text, text) TO authenticated;
