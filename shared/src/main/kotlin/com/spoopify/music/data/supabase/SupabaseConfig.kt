package com.spoopify.music.data.supabase

data class SupabaseConfig(
    val url: String = DEFAULT_SUPABASE_URL,
    val publishableKey: String = DEFAULT_SUPABASE_PUBLISHABLE_KEY,
    val authRedirectUrl: String = "https://spoopify.pages.dev/auth/callback"
) {
    val authBaseUrl: String get() = "${url.trimEnd('/')}/auth/v1"
    val restBaseUrl: String get() = "${url.trimEnd('/')}/rest/v1"
    val realtimeWebSocketUrl: String
        get() {
            val wsHost = url.trimEnd('/').replaceFirst("https://", "wss://").replaceFirst("http://", "ws://")
            return "$wsHost/realtime/v1/websocket?apikey=$publishableKey&vsn=1.0.0"
        }

    companion object {
        const val DEFAULT_SUPABASE_URL = "https://stbvqjxihectfrtaenyo.supabase.co"
        const val DEFAULT_SUPABASE_PUBLISHABLE_KEY = "sb_publishable_Sx2vVNP_UTlIDOtOqgtuYw_YJ30_ex4"
    }
}
