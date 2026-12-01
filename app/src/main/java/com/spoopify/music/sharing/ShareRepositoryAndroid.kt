package com.spoopify.music.sharing

import android.content.Context
import com.spoopify.music.data.prefs.ShareBindingStore
import com.spoopify.music.data.supabase.SupabaseAuthClient
import com.spoopify.music.data.supabase.SupabaseConfig
import okhttp3.OkHttpClient

/**
 * Android convenience factory preserving existing constructor signature for callers/tests
 * using Android [Context] SharedPreferences for `spoopify_share_links` owner secrets.
 */
fun ShareRepository(
    context: Context,
    authClient: SupabaseAuthClient,
    config: SupabaseConfig = SupabaseConfig(),
    httpClient: OkHttpClient
): ShareRepository {
    val prefs = context.applicationContext.getSharedPreferences("spoopify_share_links", Context.MODE_PRIVATE)
    val store = object : ShareBindingStore {
        override fun getBindingRaw(storageKey: String): String? = prefs.getString(storageKey, null)
        override fun saveBindingRaw(storageKey: String, value: String) {
            prefs.edit().putString(storageKey, value).apply()
        }
    }
    return ShareRepository(
        bindingStore = store,
        authClient = authClient,
        config = config,
        httpClient = httpClient
    )
}
