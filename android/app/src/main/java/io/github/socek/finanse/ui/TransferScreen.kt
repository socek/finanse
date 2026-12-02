@file:OptIn(ExperimentalMaterial3Api::class)

package io.github.socek.finanse.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.socek.finanse.data.TransferDraft
import io.github.socek.finanse.data.Wallet
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate

@Composable
fun TransferScreen(app: AppState, screen: Screen.Transfer) {
    val scope = rememberCoroutineScope()
    var wallets by remember { mutableStateOf<List<Wallet>?>(null) }
    var draft by remember { mutableStateOf<TransferDraft?>(null) }
    var errors by remember { mutableStateOf(emptyList<String>()) }
    var confirmDelete by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            val all = app.repo.wallets()
            val loaded = screen.id?.let { app.repo.transferDraft(it) }
            val from = screen.fromId ?: all.firstOrNull()?.id
            wallets = all
            draft = loaded ?: TransferDraft(
                fromId = from,
                toId = all.firstOrNull { it.id != from }?.id,
                date = LocalDate.now().toString(),
                description = "",
                amountFrom = "",
                amountTo = "",
            )
        }
    }

    fun save() {
        val current = draft ?: return
        scope.launch {
            errors = attempt { app.repo.saveTransfer(screen.id, current) }
            if (errors.isEmpty()) {
                app.changed()
                app.back()
                app.message = "Zapisano przelew."
            }
        }
    }

    Scaffold(
        topBar = {
            BackTopBar(app, if (screen.id == null) "Nowy przelew" else "Edycja przelewu") {
                if (screen.id != null) {
                    IconButton(onClick = { confirmDelete = true }) { Icon(Icons.Filled.Delete, contentDescription = "Usuń") }
                }
                IconButton(onClick = ::save) { Icon(Icons.Filled.Check, contentDescription = "Zapisz") }
            }
        },
    ) { padding ->
        val current = draft
        val all = wallets
        if (current == null || all == null) {
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            return@Scaffold
        }
        val source = all.firstOrNull { it.id == current.fromId }
        val target = all.firstOrNull { it.id == current.toId }
        val decimal = KeyboardOptions(keyboardType = KeyboardType.Decimal)
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            ErrorBox(errors)
            val label = { wallet: Wallet -> "${wallet.name} (${wallet.currency})" }
            SelectField("Z portfela", all, source, label, { draft = current.copy(fromId = it.id) }, Modifier.fillMaxWidth())
            SelectField("Do portfela", all, target, label, { draft = current.copy(toId = it.id) }, Modifier.fillMaxWidth())
            DateField("Data", current.date, { draft = current.copy(date = it) }, Modifier.fillMaxWidth())
            OutlinedTextField(
                current.description, { draft = current.copy(description = it) },
                label = { Text("Opis (domyślnie „Przelew”)") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                current.amountFrom, { draft = current.copy(amountFrom = it) },
                label = { Text("Kwota" + (source?.let { " w ${it.currency}" } ?: "")) },
                singleLine = true, keyboardOptions = decimal, modifier = Modifier.fillMaxWidth(),
            )
            if (source != null && target != null && source.currency != target.currency) {
                OutlinedTextField(
                    current.amountTo, { draft = current.copy(amountTo = it) },
                    label = { Text("Kwota w ${target.currency}") },
                    singleLine = true, keyboardOptions = decimal, modifier = Modifier.fillMaxWidth(),
                )
            }
            Button(onClick = ::save, modifier = Modifier.fillMaxWidth()) { Text("Zapisz") }
        }
    }

    if (confirmDelete && screen.id != null) {
        ConfirmDialog(
            title = "Usunąć przelew?",
            text = "Zmienią się salda obu portfeli.",
            confirm = "Usuń",
            onConfirm = {
                scope.launch {
                    errors = attempt { app.repo.deleteTransfer(screen.id) }
                    if (errors.isEmpty()) {
                        app.changed()
                        app.back()
                        app.message = "Usunięto przelew."
                    }
                }
            },
            onDismiss = { confirmDelete = false },
        )
    }
}
