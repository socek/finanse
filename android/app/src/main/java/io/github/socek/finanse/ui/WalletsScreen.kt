@file:OptIn(ExperimentalMaterial3Api::class)

package io.github.socek.finanse.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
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
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.socek.finanse.data.Money
import io.github.socek.finanse.data.WALLET_PLAIN
import io.github.socek.finanse.data.WALLET_VAT
import io.github.socek.finanse.data.Wallet
import kotlinx.coroutines.launch

/** Portfel w formularzu; `null` w polu `wallet` oznacza nowy portfel. */
private data class WalletEdit(val wallet: Wallet?)

@Composable
fun WalletsScreen(app: AppState) {
    val wallets = rememberLoaded(app) { app.repo.wallets() }
    var editing by remember { mutableStateOf<WalletEdit?>(null) }

    Scaffold(
        topBar = {
            MainTopBar(app, "Portfele") {
                IconButton(onClick = { app.open(Screen.Transfer()) }, enabled = (wallets?.size ?: 0) >= 2) {
                    Icon(Icons.Filled.SwapHoriz, contentDescription = "Przelew między portfelami")
                }
            }
        },
        floatingActionButton = {
            FloatingActionButton(onClick = { editing = WalletEdit(null) }) {
                Icon(Icons.Filled.Add, contentDescription = "Dodaj portfel")
            }
        },
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
    ) { padding ->
        if (wallets == null) return@Scaffold
        if (wallets.isEmpty()) {
            EmptyState(
                "Nie masz jeszcze portfeli.\nDodaj pierwszy przyciskiem +\nalbo wczytaj bazę z komputera w menu ⋮ → Baza danych.",
                Modifier.padding(padding),
            )
            return@Scaffold
        }
        val totals = wallets.groupBy { it.currency }.mapValues { (_, list) -> list.sumOf { it.balanceCents } }
        LazyColumn(
            Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 88.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp)) {
                        Text("Razem", style = MaterialTheme.typography.labelLarge)
                        totals.toSortedMap().forEach { (currency, cents) ->
                            Text(Money.format(cents, currency), style = MaterialTheme.typography.headlineSmall)
                        }
                    }
                }
            }
            items(wallets, key = { it.id }) { wallet ->
                Card(
                    Modifier
                        .fillMaxWidth()
                        .clickable { app.showWallet(wallet.id) },
                ) {
                    Row(Modifier.padding(start = 16.dp, top = 12.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(wallet.name, style = MaterialTheme.typography.titleMedium)
                                if (wallet.hasVat) {
                                    Spacer(Modifier.width(8.dp))
                                    AssistChip(onClick = {}, label = { Text("VAT") })
                                }
                            }
                            val colors = LocalAmountColors.current
                            Text(
                                Money.format(wallet.balanceCents, wallet.currency),
                                style = MaterialTheme.typography.titleLarge,
                                color = if (wallet.balanceCents < 0) colors.expense else MaterialTheme.colorScheme.onSurface,
                            )
                        }
                        IconButton(onClick = { editing = WalletEdit(wallet) }) {
                            Icon(Icons.Filled.Edit, contentDescription = "Edytuj portfel")
                        }
                    }
                }
            }
        }
    }

    editing?.let { edit -> WalletDialog(app, edit.wallet) { editing = null } }
}

@Composable
private fun WalletDialog(app: AppState, wallet: Wallet?, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf(wallet?.name ?: "") }
    var currency by remember { mutableStateOf(wallet?.currency ?: "PLN") }
    var initial by remember { mutableStateOf(wallet?.let { Money.formatInput(it.initialCents) } ?: "0,00") }
    var vat by remember { mutableStateOf(wallet?.hasVat ?: false) }
    var errors by remember { mutableStateOf(emptyList<String>()) }
    var confirmDelete by remember { mutableStateOf<Long?>(null) }

    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(if (wallet == null) "Nowy portfel" else "Edycja portfela") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ErrorBox(errors)
                OutlinedTextField(
                    name, { name = it }, label = { Text("Nazwa") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                )
                OutlinedTextField(
                    currency, { currency = it.uppercase().take(3) }, label = { Text("Waluta") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters),
                )
                OutlinedTextField(
                    initial, { initial = it }, label = { Text("Saldo początkowe") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                )
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable { vat = !vat }) {
                    Checkbox(vat, { vat = it })
                    Text("Portfel z VAT (stawki przy produktach)")
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                scope.launch {
                    errors = attempt {
                        app.repo.saveWallet(wallet?.id, name, currency, initial, if (vat) WALLET_VAT else WALLET_PLAIN)
                    }
                    if (errors.isEmpty()) {
                        app.changed()
                        onClose()
                    }
                }
            }) { Text("Zapisz") }
        },
        dismissButton = {
            Row {
                if (wallet != null) {
                    TextButton(onClick = {
                        scope.launch {
                            var count = 0L
                            val problems = attempt { count = app.repo.walletEntryCount(wallet.id) }
                            if (problems.isEmpty()) confirmDelete = count else errors = problems
                        }
                    }) { Text("Usuń", color = MaterialTheme.colorScheme.error) }
                }
                TextButton(onClick = onClose) { Text("Anuluj") }
            }
        },
    )

    confirmDelete?.let { count ->
        ConfirmDialog(
            title = "Usunąć portfel „${wallet?.name}”?",
            text = if (count > 0) "Razem z portfelem znikną jego transakcje: $count. Tej operacji nie da się cofnąć w telefonie."
            else "Portfel nie ma transakcji.",
            confirm = "Usuń",
            onConfirm = {
                scope.launch {
                    errors = attempt { app.repo.deleteWallet(wallet!!.id) }
                    if (errors.isEmpty()) {
                        app.changed()
                        onClose()
                    }
                }
            },
            onDismiss = { confirmDelete = null },
        )
    }
}
