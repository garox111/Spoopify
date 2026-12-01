package com.spoopify.music.social

import android.Manifest
import android.app.Activity
import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.spoopify.music.MainActivity
import com.spoopify.music.R
import com.spoopify.music.domain.model.DirectMessageItem

/**
 * Tracks whether Spoopify currently has a visible foreground Activity and dispatches
 * high-priority local notifications for incoming friend chat messages when the user
 * is not in the app.
 */
class ChatNotificationManager(
    application: Application
) {
    private val context: Context = application.applicationContext
    private val notificationManager =
        context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    @Volatile
    private var startedActivityCount: Int = 0

    @Volatile
    var isAppInForeground: Boolean = false
        private set

    private val seenMessageIds = LinkedHashSet<String>()

    init {
        ensureChannel()
        application.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityStarted(activity: Activity) {
                startedActivityCount++
                isAppInForeground = startedActivityCount > 0
            }
            override fun onActivityResumed(activity: Activity) {
                isAppInForeground = true
            }
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) {
                startedActivityCount = (startedActivityCount - 1).coerceAtLeast(0)
                isAppInForeground = startedActivityCount > 0
            }
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Friend Messages",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Notifications for incoming Spoopify direct messages and music shares"
                enableVibration(true)
            }
            notificationManager.createNotificationChannel(channel)
        }
    }

    fun notifyIncomingMessageIfNotInApp(
        message: DirectMessageItem,
        isFromCurrentUser: Boolean
    ) {
        if (isFromCurrentUser || isAppInForeground) return
        val shouldNotify = synchronized(seenMessageIds) {
            if (!seenMessageIds.add(message.id)) {
                false
            } else {
                while (seenMessageIds.size > 250) {
                    val first = seenMessageIds.firstOrNull() ?: break
                    seenMessageIds.remove(first)
                }
                true
            }
        }
        if (!shouldNotify) return

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }

        val senderLabel = "@${message.senderUsername.removePrefix("@")}"
        val preview = when {
            !message.imageUrl.isNullOrBlank() && message.body.isBlank() -> "Sent a photo"
            !message.imageUrl.isNullOrBlank() -> "Photo: ${message.body}"
            else -> message.body
        }

        val tapIntent = Intent(context, MainActivity::class.java).apply {
            action = ACTION_OPEN_DIRECT_CHAT
            putExtra(EXTRA_CHAT_SENDER_ID, message.senderId)
            putExtra(EXTRA_CHAT_CONVERSATION_ID, message.conversationId)
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            message.senderId.hashCode(),
            tapIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_music_notification)
            .setContentTitle(senderLabel)
            .setContentText(preview)
            .setStyle(NotificationCompat.BigTextStyle().bigText(preview))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()

        runCatching {
            NotificationManagerCompat.from(context).notify(
                notificationIdForUser(message.senderId),
                notification
            )
        }
    }

    fun cancelForUser(senderUserId: String) {
        runCatching {
            NotificationManagerCompat.from(context).cancel(notificationIdForUser(senderUserId))
        }
    }

    private fun notificationIdForUser(userId: String): Int = 9000 + (userId.hashCode() and 0x0FFF)

    companion object {
        const val CHANNEL_ID = "spoopify_chat_messages"
        const val ACTION_OPEN_DIRECT_CHAT = "com.spoopify.music.ACTION_OPEN_DIRECT_CHAT"
        const val EXTRA_CHAT_SENDER_ID = "extra_chat_sender_id"
        const val EXTRA_CHAT_CONVERSATION_ID = "extra_chat_conversation_id"
    }
}
