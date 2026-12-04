package io.github.socek.finanse.notifications

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import androidx.core.app.NotificationManagerCompat

/**
 * Odbiera powiadomienia i zapisuje w skrzynce tylko te z wybranych aplikacji bankowych,
 * w których jest kwota. Treści innych powiadomień nie czyta ani nie zapisuje.
 */
class PaymentNotificationListener : NotificationListenerService() {
    override fun onNotificationPosted(notification: StatusBarNotification) {
        try {
            val inbox = Inbox.get(applicationContext)
            if (notification.packageName !in inbox.enabledSources()) return
            val data = notification.notification ?: return
            // Podsumowanie grupy powtarza treść pojedynczych powiadomień.
            if (data.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
            val extras = data.extras
            val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
            val text = (extras.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: extras.getCharSequence(Notification.EXTRA_TEXT))
                ?.toString().orEmpty()
            val payment = PaymentParser.parse(title, text) ?: return
            inbox.add(notification.packageName, notification.postTime, title, text, payment)
        } catch (error: Exception) {
            // Błąd jednego powiadomienia nie może zatrzymać usługi.
            Log.w("Finanse", "Nie udało się odczytać powiadomienia", error)
        }
    }

    companion object {
        fun isEnabled(context: Context): Boolean =
            context.packageName in NotificationManagerCompat.getEnabledListenerPackages(context)

        fun component(context: Context) = ComponentName(context, PaymentNotificationListener::class.java)
    }
}
