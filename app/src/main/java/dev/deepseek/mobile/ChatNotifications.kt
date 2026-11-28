package dev.deepseek.mobile

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri

internal object ChatNotifications {
    @Volatile var reading = ""

    fun show(
        context: Context,
        service: String,
        room: String,
        title: String,
        summary: String,
        avatar: android.graphics.Bitmap? = null,
    ) {
        if (MainActivity.inForeground && reading == "$service/$room") return
        val manager = context.getSystemService(NotificationManager::class.java)
        if (!manager.areNotificationsEnabled()) return
        try {
            val channel = "role-chat"
            manager.createNotificationChannel(
                NotificationChannel(channel, "角色聊天", NotificationManager.IMPORTANCE_DEFAULT),
            )
            val link =
                Intent(context, MainActivity::class.java)
                    .setAction(MainActivity.OPEN_CHAT)
                    .setData(
                        Uri.Builder()
                            .scheme("dsha-chat")
                            .authority("conversation")
                            .appendPath(service)
                            .appendPath(room)
                            .build(),
                    )
                    .putExtra("chatService", service)
                    .putExtra("chatRoom", room)
                    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            val tap =
                PendingIntent.getActivity(
                    context,
                    0,
                    link,
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                )
            manager.notify(
                "$service/$room",
                1,
                Notification.Builder(context, channel)
                    .setSmallIcon(R.drawable.ic_notification)
                    .setContentTitle(title)
                    .setContentText(summary)
                    .setStyle(Notification.BigTextStyle().bigText(summary))
                    .setLargeIcon(avatar)
                    .setCategory(Notification.CATEGORY_MESSAGE)
                    .setGroup("dsha.conversation.$service.$room")
                    .setGroupSummary(false)
                    .setContentIntent(tap)
                    .setAutoCancel(true)
                    .build(),
            )
        } catch (cancel: kotlinx.coroutines.CancellationException) {
            throw cancel
        } catch (e: Exception) {
            android.util.Log.w("ChatNotifications", "通知未显示：${e.javaClass.simpleName}")
        }
    }
}
