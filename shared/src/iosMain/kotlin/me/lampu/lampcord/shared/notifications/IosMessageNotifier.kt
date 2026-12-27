package me.lampu.lampcord.shared.notifications

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import platform.Foundation.NSError
import platform.UIKit.UIApplication
import platform.UIKit.UIApplicationState
import platform.UserNotifications.UNAuthorizationOptionAlert
import platform.UserNotifications.UNAuthorizationOptionBadge
import platform.UserNotifications.UNAuthorizationOptionSound
import platform.UserNotifications.UNAuthorizationOptions
import platform.UserNotifications.UNMutableNotificationContent
import platform.UserNotifications.UNNotificationAction
import platform.UserNotifications.UNNotificationCategory
import platform.UserNotifications.UNNotificationRequest
import platform.UserNotifications.UNNotificationSound
import platform.UserNotifications.UNUserNotificationCenter
import me.lampu.lampcord.shared.settings.Settings
import me.lampu.lampcord.shared.model.previewText
import me.lampu.lampcord.shared.state.NotificationStore
import me.lampu.lampcord.shared.utils.Logging

@OptIn(ExperimentalForeignApi::class)
class IosMessageNotifier(
    private val notificationStore: NotificationStore
) : MessageNotifier {

    private var presentJob = SupervisorJob()
    private var scope = CoroutineScope(presentJob + Dispatchers.Main)

    private val deliveredByChannel = mutableMapOf<String, MutableSet<String>>()

    override val isInForeground: Boolean
        get() = UIApplication.sharedApplication.applicationState ==
            UIApplicationState.UIApplicationStateActive

    override fun showMessageNotification(data: IncomingNotificationData) {
        if (data.pushType == NotificationPushType.CALL_RING) return

        if (isInForeground) {
            notificationStore.show(data)
            return
        }
        val expectedAccountId = Settings.shared.activeAccountScopeId?.takeIf { it.isNotBlank() } ?: return
        scope.launch { present(data, expectedAccountId) }
    }

    override fun dismissChannelNotifications(channelId: String) {
        val ids = deliveredByChannel.remove(channelId)?.toList().orEmpty()
        if (ids.isNotEmpty()) {
            UNUserNotificationCenter.currentNotificationCenter().removeDeliveredNotificationsWithIdentifiers(ids)
        }
        notificationStore.dismissChannel(channelId)
    }

    override fun dismissAllNotifications() {
        presentJob.cancel()
        presentJob = SupervisorJob()
        scope = CoroutineScope(presentJob + Dispatchers.Main)
        deliveredByChannel.clear()
        UNUserNotificationCenter.currentNotificationCenter().removeAllDeliveredNotifications()
        notificationStore.dismissAll()
    }

    private suspend fun present(data: IncomingNotificationData, expectedAccountId: String) = withContext(Dispatchers.Main) {
        if (!Settings.shared.notificationsEnabled) return@withContext
        if (Settings.shared.activeAccountScopeId != expectedAccountId) return@withContext
        if (!ensurePermission()) return@withContext
        // Re-verify active account after async permission prompt so an old-account notification never posts under a new account
        if (Settings.shared.activeAccountScopeId != expectedAccountId) return@withContext

        val channelId = data.message.channel_id
        val conversation = if (data.isDm) {
            data.authorDisplayName
        } else {
            data.channelLabel ?: data.authorDisplayName
        }

        val content = UNMutableNotificationContent().apply {
            setTitle(conversation)
            setBody(preview(data))
            setCategoryIdentifier(MESSAGE_CATEGORY)
            setUserInfo(
                mapOf(
                    "channel_id" to channelId,
                    "guild_id" to (data.message.guild_id ?: ""),
                    "account_id" to expectedAccountId,
                )
            )
            if (Settings.shared.notificationSound) {
                setSound(UNNotificationSound.defaultSound)
            }
        }

        val center = UNUserNotificationCenter.currentNotificationCenter()
        center.setNotificationCategories(setOf(category()))

        val identifier = "$channelId:${data.message.id}"
        center.addNotificationRequest(
            UNNotificationRequest.requestWithIdentifier(identifier, content, null)
        ) { error: NSError? ->
            if (error != null) {
                Logging.w(TAG, "Unable to post a notification for $channelId")
            }
        }
        deliveredByChannel.getOrPut(channelId) { mutableSetOf() }.add(identifier)
    }

    private fun category() = UNNotificationCategory.categoryWithIdentifier(
        identifier = MESSAGE_CATEGORY,
        actions = emptyList<UNNotificationAction>(),
        intentIdentifiers = emptyList<String>(),
        options = 0uL
    )

    private suspend fun ensurePermission(): Boolean =
        suspendCancellableCoroutine { continuation ->
            val options: UNAuthorizationOptions =
                UNAuthorizationOptionAlert or
                    UNAuthorizationOptionSound or
                    UNAuthorizationOptionBadge
            UNUserNotificationCenter.currentNotificationCenter()
                .requestAuthorizationWithOptions(options) { granted, error ->
                    if (error != null) {
                        Logging.w(TAG, "Notification permission request failed")
                    }
                    if (continuation.isActive) continuation.resume(granted)
                }
        }

    private fun preview(data: IncomingNotificationData): String {
        if (!Settings.shared.showMessagePreview) return "New message"
        val message = data.message
        return when {
            message.previewText.isNotBlank() -> message.previewText
            message.attachments.isNotEmpty() -> "Sent an attachment"
            message.sticker_items?.isNotEmpty() == true -> "Sent a sticker"
            message.embeds.isNotEmpty() -> "Sent an embed"
            else -> "New message"
        }
    }

    private companion object {
        const val TAG = "notifications"
        const val MESSAGE_CATEGORY = "me.lampu.lampcord.MESSAGES"
    }
}