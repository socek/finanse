@file:OptIn(ExperimentalMaterial3Api::class)

package io.github.socek.finanse.ui

import android.app.Activity
import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.google.android.gms.auth.api.identity.Identity
import io.github.socek.finanse.data.DriveFolder
import io.github.socek.finanse.data.GoogleDrive
import io.github.socek.finanse.data.SyncException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class SyncAction { Sync, Start, Join }

/**
 * Synchronizacja w tle. `quiet` (automatyczna) nie pokazuje komunikatu, gdy nic się nie
 * zmieniło ani gdy się nie udała; błąd zostaje w stanie na ekranie bazy danych.
 */
suspend fun AppState.runSync(context: Context, action: SyncAction, quiet: Boolean = false) {
    if (syncing) return
    syncing = true
    try {
        val token = GoogleDrive.silentToken(context)
        val drive = storage.driveSync
        val (message, changed) = withContext(Dispatchers.IO) {
            when (action) {
                SyncAction.Start -> {
                    drive.start(token)
                    "Włączono synchronizację. Teraz dołącz na komputerze." to false
                }
                SyncAction.Join -> {
                    val result = drive.join(token)
                    syncResultText(result.sent, result.received, result.warnings.size, joined = true) to true
                }
                SyncAction.Sync -> {
                    val result = drive.synchronize(token)
                    syncResultText(result.sent, result.received, result.warnings.size) to (result.received > 0)
                }
            }
        }
        syncStatus = null
        if (changed) reload()
        if (!quiet || changed) this.message = message
    } catch (error: Exception) {
        val text = if (error is SyncException) error.message else "Synchronizacja nie powiodła się: ${error.message}"
        syncStatus = text
        if (!quiet) this.message = text
    } finally {
        syncing = false
    }
}

private fun syncResultText(sent: Int, received: Int, skipped: Int, joined: Boolean = false): String {
    val start = if (joined) "Pobrano dane z Dysku i włączono synchronizację." else "Zsynchronizowano: wysłano zmian $sent, pobrano $received."
    return if (skipped > 0) "$start Pominięto zmian: $skipped." else start
}

/** Część ekranu bazy danych: połączenie z Google i synchronizacja z komputerem. */
@Composable
fun SyncSection(app: AppState) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val enabled = rememberLoaded(app, app.syncing) { app.storage.driveSync.enabled() } ?: false
    val lastSync = rememberLoaded(app, app.syncing) { app.storage.driveSync.lastSync() }
    var confirm by remember { mutableStateOf<SyncAction?>(null) }
    var confirmLeave by remember { mutableStateOf(false) }

    val consent = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        if (result.resultCode != Activity.RESULT_OK) {
            app.message = "Nie udzielono dostępu do Google Drive."
            return@rememberLauncherForActivityResult
        }
        try {
            val authorization = Identity.getAuthorizationClient(context).getAuthorizationResultFromIntent(result.data)
            if (authorization.accessToken != null) {
                app.setGoogle(true)
                app.message = "Połączono z kontem Google."
            }
        } catch (error: Exception) {
            app.message = "Nie udało się połączyć z Google: ${error.message}"
        }
    }

    fun connect() {
        scope.launch {
            try {
                val result = GoogleDrive.authorize(context)
                val pending = result.pendingIntent
                if (result.hasResolution() && pending != null) {
                    consent.launch(IntentSenderRequest.Builder(pending.intentSender).build())
                } else {
                    app.setGoogle(true)
                    app.message = "Połączono z kontem Google."
                }
            } catch (error: Exception) {
                app.message = "Nie udało się połączyć z Google: ${error.message}. " +
                    "Sprawdź, czy w Google Cloud jest klient Android tej aplikacji (instrukcja w README)."
            }
        }
    }

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Synchronizacja z komputerem", style = MaterialTheme.typography.titleMedium)
            Text(
                when {
                    !app.googleConnected -> "Telefon i komputer wymieniają zmiany przez folder „${DriveFolder.FOLDER_NAME}” na Twoim Dysku Google."
                    enabled -> "Włączona." + (lastSync?.let { " Ostatnia synchronizacja: $it." } ?: " Jeszcze nie synchronizowano.")
                    else -> "Wyłączona. Dołącz do synchronizacji zaczętej na komputerze albo zacznij ją od danych z telefonu."
                },
                style = MaterialTheme.typography.bodyMedium,
            )
            app.syncStatus?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            if (app.syncing) LinearProgressIndicator(Modifier.fillMaxWidth())
            when {
                !app.googleConnected -> Button(onClick = ::connect, modifier = Modifier.fillMaxWidth()) {
                    Text("Połącz z kontem Google")
                }
                !enabled -> {
                    Button(onClick = { confirm = SyncAction.Join }, enabled = !app.syncing, modifier = Modifier.fillMaxWidth()) {
                        Text("Dołącz i pobierz dane z Dysku")
                    }
                    OutlinedButton(onClick = { confirm = SyncAction.Start }, enabled = !app.syncing, modifier = Modifier.fillMaxWidth()) {
                        Text("Zacznij z danymi z tego telefonu")
                    }
                }
                else -> {
                    Button(
                        onClick = { scope.launch { app.runSync(context, SyncAction.Sync) } },
                        enabled = !app.syncing,
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Synchronizuj teraz") }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Automatycznie po uruchomieniu i po zmianach", modifier = Modifier.weight(1f))
                        Switch(checked = app.syncAuto, onCheckedChange = { app.setAutoSync(it) })
                    }
                    TextButton(onClick = { confirmLeave = true }, enabled = !app.syncing) { Text("Wyłącz synchronizację") }
                }
            }
            if (app.googleConnected && !app.syncing) {
                TextButton(onClick = {
                    app.setGoogle(false)
                    app.syncStatus = null
                }) { Text("Rozłącz konto Google") }
            }
        }
    }

    confirm?.let { action ->
        ConfirmDialog(
            title = if (action == SyncAction.Join) "Pobrać dane z Dysku?" else "Zacząć od danych z telefonu?",
            text = if (action == SyncAction.Join) {
                "Dane w telefonie zostaną zastąpione danymi synchronizacji z Dysku. Obecna baza trafi najpierw do kopii w telefonie."
            } else {
                "Na Dysk trafi kopia danych z telefonu. Jeśli jest tam synchronizacja z komputera, zacznie się od nowa, a komputer będzie musiał dołączyć ponownie."
            },
            confirm = if (action == SyncAction.Join) "Pobierz" else "Zacznij",
            onConfirm = { scope.launch { app.runSync(context, action) } },
            onDismiss = { confirm = null },
        )
    }
    if (confirmLeave) {
        ConfirmDialog(
            title = "Wyłączyć synchronizację?",
            text = "Dane zostaną w telefonie i na Dysku. Żeby ją włączyć ponownie, trzeba będzie dołączyć od nowa.",
            confirm = "Wyłącz",
            onConfirm = {
                scope.launch {
                    val errors = attempt { app.storage.driveSync.leave() }
                    if (errors.isNotEmpty()) app.message = errors.joinToString("\n")
                    app.reload()
                }
            },
            onDismiss = { confirmLeave = false },
        )
    }
}
