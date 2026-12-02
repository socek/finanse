@file:OptIn(ExperimentalMaterial3Api::class)

package io.github.socek.finanse.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import java.io.File
import java.text.DateFormat
import java.util.Date

/** Źródło przywracanej bazy: plik wybrany w telefonie albo kopia zrobiona przez aplikację. */
private sealed interface RestoreSource {
    data class Picked(val uri: Uri) : RestoreSource
    data class Backup(val file: File) : RestoreSource
}

@Composable
fun DatabaseScreen(app: AppState) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val storage = app.storage
    val info = rememberLoaded(app) { storage.info() }
    val backups = rememberLoaded(app) { storage.backups() }
    var errors by remember { mutableStateOf(emptyList<String>()) }
    var restoring by remember { mutableStateOf<RestoreSource?>(null) }
    var busy by remember { mutableStateOf(false) }

    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            busy = true
            errors = attempt {
                val output = context.contentResolver.openOutputStream(uri) ?: error("Nie da się zapisać pliku.")
                output.use { storage.export(it) }
            }
            busy = false
            if (errors.isEmpty()) app.message = "Zapisano kopię bazy."
        }
    }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) restoring = RestoreSource.Picked(uri)
    }

    Scaffold(topBar = { BackTopBar(app, "Baza danych i synchronizacja") }) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            ErrorBox(errors)
            SyncSection(app)
            SectionTitle("Plik bazy", Modifier.padding(top = 8.dp))
            info?.let {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text("Portfele: ${it.wallets}, transakcje: ${it.transactions}")
                        Text("Rozmiar: ${"%.1f".format(it.sizeBytes / 1024.0)} KB, schemat w wersji ${it.schemaVersion}")
                    }
                }
            }
            Text(
                "Telefon i komputer używają tej samej bazy. Żeby przenieść dane, zapisz kopię " +
                    "na jednym urządzeniu i przywróć ją na drugim: na komputerze to plik " +
                    "~/.finanse/finanse.db albo opcja przywracania kopii w aplikacji.",
                style = MaterialTheme.typography.bodyMedium,
            )
            Button(
                onClick = { exportLauncher.launch(storage.exportFileName()) },
                enabled = !busy,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Filled.FileUpload, null)
                Text("Zapisz kopię bazy do pliku", Modifier.padding(start = 8.dp))
            }
            OutlinedButton(
                onClick = { importLauncher.launch(arrayOf("*/*")) },
                enabled = !busy,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Filled.FileDownload, null)
                Text("Wczytaj bazę z pliku", Modifier.padding(start = 8.dp))
            }

            SectionTitle("Kopie w telefonie", Modifier.padding(top = 8.dp))
            Text(
                "Aplikacja robi kopię przy każdym uruchomieniu i przed każdym przywróceniem.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (backups.isNullOrEmpty()) {
                Text("Na razie nie ma kopii.", style = MaterialTheme.typography.bodyMedium)
            }
            backups.orEmpty().forEach { file ->
                ListItem(
                    headlineContent = { Text(file.name) },
                    supportingContent = {
                        Text("${DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, POLISH).format(Date(file.lastModified()))} · ${file.length() / 1024} KB")
                    },
                    trailingContent = {
                        TextButton(onClick = { restoring = RestoreSource.Backup(file) }, enabled = !busy) { Text("Przywróć") }
                    },
                )
            }
        }
    }

    restoring?.let { source ->
        ConfirmDialog(
            title = "Zastąpić bazę w telefonie?",
            text = "Wszystkie obecne dane w telefonie zostaną zastąpione zawartością " +
                (if (source is RestoreSource.Backup) "kopii ${source.file.name}" else "wybranego pliku") +
                ". Obecna baza trafi najpierw do kopii w telefonie.",
            confirm = "Zastąp",
            onConfirm = {
                scope.launch {
                    busy = true
                    var savedAs = ""
                    errors = attempt {
                        savedAs = when (source) {
                            is RestoreSource.Backup -> storage.restore(source.file)
                            is RestoreSource.Picked -> storage.restore(
                                context.contentResolver.openInputStream(source.uri) ?: error("Nie da się otworzyć pliku."),
                            )
                        }
                    }
                    busy = false
                    if (errors.isEmpty()) {
                        app.changed()
                        app.message = "Wczytano bazę. Poprzednia jest w kopii $savedAs."
                    }
                }
            },
            onDismiss = { restoring = null },
        )
    }
}
