@file:OptIn(ExperimentalMaterial3Api::class)

package io.github.socek.finanse.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ClearAll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import io.github.socek.finanse.notifications.Inbox
import io.github.socek.finanse.notifications.InboxItem
import io.github.socek.finanse.notifications.PAYMENT_SOURCES
import io.github.socek.finanse.notifications.PaymentNotificationListener
import io.github.socek.finanse.notifications.sourceName
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

/** Liczba płatności z powiadomień, które czekają na przejrzenie. */
@Composable
fun pendingPayments(): Int {
    val inbox = Inbox.get(LocalContext.current)
    val count by inbox.pending.collectAsState()
    return count
}

private fun openListenerSettings(context: Context) {
    val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS).putExtra(
            Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME,
            PaymentNotificationListener.component(context).flattenToString(),
        )
    } else {
        Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
    }
    try {
        context.startActivity(intent)
    } catch (_: Exception) {
        context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
    }
}

private fun openAppDetails(context: Context) {
    context.startActivity(
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)),
    )
}

/**
 * Skrzynka płatności z powiadomień banków. Nic nie trafia do portfeli samo: „Dodaj” otwiera
 * formularz transakcji z kwotą, datą i podpowiedzią sklepu, portfela i kategorii.
 */
@Composable
fun InboxScreen(app: AppState) {
    val context = LocalContext.current
    val inbox = Inbox.get(context)
    val pending = pendingPayments()
    var enabled by remember { mutableStateOf(PaymentNotificationListener.isEnabled(context)) }
    var sources by remember { mutableStateOf(inbox.enabledSources()) }
    var items by remember { mutableStateOf<List<InboxItem>?>(null) }
    var confirmClear by remember { mutableStateOf(false) }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { enabled = PaymentNotificationListener.isEnabled(context) }
    LaunchedEffect(pending, app.version) { items = withContext(Dispatchers.IO) { inbox.pendingItems() } }

    Scaffold(
        topBar = {
            BackTopBar(app, "Płatności z powiadomień") {
                if (pending > 0) {
                    IconButton(onClick = { confirmClear = true }) { Icon(Icons.Filled.ClearAll, contentDescription = "Odrzuć wszystkie") }
                }
            }
        },
    ) { padding ->
        LazyColumn(
            Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item(key = "setup") {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (enabled) {
                            Text("Odczyt powiadomień jest włączony.", style = MaterialTheme.typography.titleSmall)
                            Text(
                                "Płatności z wybranych aplikacji pojawią się tutaj. Dodajesz je sam; pozostałych powiadomień aplikacja nie zapisuje.",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        } else {
                            Text("Włącz odczyt powiadomień", style = MaterialTheme.typography.titleSmall)
                            Text(
                                "Na liście dostępu do powiadomień włącz „Finanse”. Jeśli przełącznik jest szary albo Android pisze o ustawieniu z ograniczeniami, " +
                                    "otwórz informacje o aplikacji, w menu ⋮ wybierz „Zezwól na ustawienia z ograniczeniami” i spróbuj ponownie. " +
                                    "Tak Android chroni dostęp do powiadomień dla aplikacji spoza Sklepu Play.",
                                style = MaterialTheme.typography.bodySmall,
                            )
                            Button(onClick = { openListenerSettings(context) }, modifier = Modifier.fillMaxWidth()) {
                                Text("Włącz dostęp do powiadomień")
                            }
                            OutlinedButton(onClick = { openAppDetails(context) }, modifier = Modifier.fillMaxWidth()) {
                                Text("Informacje o aplikacji")
                            }
                        }
                        PAYMENT_SOURCES.forEach { source ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(source.name, modifier = Modifier.weight(1f))
                                Switch(
                                    checked = source.packageName in sources,
                                    onCheckedChange = { checked ->
                                        inbox.setSourceEnabled(source.packageName, checked)
                                        sources = inbox.enabledSources()
                                    },
                                )
                            }
                        }
                    }
                }
            }
            val list = items
            when {
                list == null -> Unit
                list.isEmpty() -> item(key = "empty") {
                    EmptyState("Nie ma płatności do dodania. Pojawią się tu po następnej płatności kartą, BLIK-iem albo przelewie.")
                }
                else -> items(list, key = { it.id }) { item ->
                    InboxCard(
                        item,
                        onAdd = { app.open(Screen.Transaction(kind = item.kind, notificationId = item.id)) },
                        onDismiss = { inbox.dismiss(item.id) },
                    )
                }
            }
        }
    }

    if (confirmClear) {
        ConfirmDialog(
            title = "Odrzucić wszystkie?",
            text = "Płatności znikną ze skrzynki. Transakcji nie dodasz już z tych powiadomień.",
            confirm = "Odrzuć",
            onConfirm = { inbox.dismissAll() },
            onDismiss = { confirmClear = false },
        )
    }
}

@Composable
private fun InboxCard(item: InboxItem, onAdd: () -> Unit, onDismiss: () -> Unit) {
    val time = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, POLISH).format(Date(item.postedAt))
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    item.merchant ?: item.title.ifBlank { sourceName(item.source) },
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                AmountText(item.cents, item.currency, item.kind)
            }
            Text("${sourceName(item.source)} · $time", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(
                listOf(item.title, item.text).filter { it.isNotBlank() }.joinToString(" — "),
                style = MaterialTheme.typography.bodySmall,
                maxLines = 3,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 4.dp)) {
                Button(onClick = onAdd) { Text("Dodaj") }
                TextButton(onClick = onDismiss) { Text("Odrzuć") }
            }
        }
    }
}
