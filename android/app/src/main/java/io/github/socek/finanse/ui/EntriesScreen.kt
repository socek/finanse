@file:OptIn(ExperimentalMaterial3Api::class)

package io.github.socek.finanse.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.socek.finanse.data.EXPENSE
import io.github.socek.finanse.data.INCOME
import io.github.socek.finanse.data.Money
import io.github.socek.finanse.data.TransactionEntry
import io.github.socek.finanse.data.TransferEntry

@Composable
fun EntriesScreen(app: AppState) {
    val wallets = rememberLoaded(app) { app.repo.wallets() }
    val selected = app.walletFilter.filter { id -> wallets?.any { it.id == id } ?: true }.toSet()
    val shownIds = if (selected.isEmpty()) wallets.orEmpty().map { it.id } else selected.toList()
    val month = app.month
    val list = rememberLoaded(app, shownIds, month, app.search) {
        app.repo.entries(shownIds, month.atDay(1).toString(), month.atEndOfMonth().toString(), app.search)
    }
    var addMenu by remember { mutableStateOf(false) }
    var searching by remember { mutableStateOf(app.search.isNotEmpty()) }
    val defaultWallet = selected.singleOrNull()

    Scaffold(
        topBar = {
            MainTopBar(app, "Operacje") {
                IconButton(onClick = {
                    searching = !searching
                    if (!searching) app.search = ""
                }) { Icon(if (searching) Icons.Filled.Clear else Icons.Filled.Search, contentDescription = "Szukaj") }
            }
        },
        floatingActionButton = {
            if (!wallets.isNullOrEmpty()) {
                Box {
                    FloatingActionButton(onClick = { addMenu = true }) { Icon(Icons.Filled.Add, contentDescription = "Dodaj") }
                    DropdownMenu(expanded = addMenu, onDismissRequest = { addMenu = false }) {
                        DropdownMenuItem(text = { Text("Wydatek") }, onClick = {
                            addMenu = false
                            app.open(Screen.Transaction(kind = EXPENSE, walletId = defaultWallet))
                        })
                        DropdownMenuItem(text = { Text("Przychód") }, onClick = {
                            addMenu = false
                            app.open(Screen.Transaction(kind = INCOME, walletId = defaultWallet))
                        })
                        if (wallets.size >= 2) {
                            DropdownMenuItem(text = { Text("Przelew") }, onClick = {
                                addMenu = false
                                app.open(Screen.Transfer(fromId = defaultWallet))
                            })
                        }
                    }
                }
            }
        },
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            if (searching) {
                OutlinedTextField(
                    value = app.search,
                    onValueChange = { app.search = it },
                    placeholder = { Text("Opis, produkt, tag…") },
                    singleLine = true,
                    leadingIcon = { Icon(Icons.Filled.Search, null) },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                )
            }
            Row(
                Modifier
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilterChip(
                    selected = selected.isEmpty(),
                    onClick = { app.walletFilter = emptySet() },
                    label = { Text("Wszystkie") },
                )
                wallets.orEmpty().forEach { wallet ->
                    FilterChip(
                        selected = wallet.id in selected,
                        onClick = {
                            app.walletFilter = if (wallet.id in selected) selected - wallet.id else selected + wallet.id
                        },
                        label = { Text(wallet.name) },
                    )
                }
            }
            MonthSwitcher(month, { app.month = it })
            if (list != null && (list.income.isNotEmpty() || list.expense.isNotEmpty())) {
                Totals(list.income, list.expense, Modifier.padding(horizontal = 16.dp))
            }
            HorizontalDivider(Modifier.padding(top = 8.dp))
            when {
                list == null -> Unit
                list.days.isEmpty() -> EmptyState(
                    if (app.search.isNotBlank()) "Brak operacji pasujących do „${app.search.trim()}” w tym miesiącu."
                    else "Brak operacji w tym miesiącu.",
                )
                else -> LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 88.dp)) {
                    list.days.forEach { day ->
                        item(key = "day-${day.date}") {
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .background(MaterialTheme.colorScheme.surfaceContainer)
                                    .padding(horizontal = 16.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(formatDay(day.date), style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
                                Totals(day.income, day.expense, compact = true)
                            }
                        }
                        items(day.entries, key = { entry -> (if (entry is TransferEntry) "tr-" else "tx-") + entry.id }) { entry ->
                            when (entry) {
                                is TransactionEntry -> TransactionItem(entry, showWallet = shownIds.size > 1) {
                                    app.open(Screen.Transaction(id = entry.id))
                                }
                                is TransferEntry -> TransferItem(entry) { app.open(Screen.Transfer(id = entry.id)) }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Totals(income: Map<String, Long>, expense: Map<String, Long>, modifier: Modifier = Modifier, compact: Boolean = false) {
    val colors = LocalAmountColors.current
    val style = if (compact) MaterialTheme.typography.labelMedium else MaterialTheme.typography.bodyMedium
    Column(modifier, horizontalAlignment = if (compact) Alignment.End else Alignment.Start) {
        if (income.isNotEmpty()) {
            Text((if (compact) "" else "Przychody: ") + Money.formatTotals(income, "+"), color = colors.income, style = style)
        }
        if (expense.isNotEmpty()) {
            Text((if (compact) "" else "Wydatki: ") + Money.formatTotals(expense, "−"), color = colors.expense, style = style)
        }
    }
}

@Composable
private fun TransactionItem(entry: TransactionEntry, showWallet: Boolean, onClick: () -> Unit) {
    val details = buildList {
        if (showWallet) add(entry.walletName)
        val products = entry.products.map { it.name }.filter { it != entry.description }
        if (products.isNotEmpty()) add(products.joinToString(", "))
        val categories = entry.products.mapNotNull { it.categoryName }.distinct()
        if (categories.isNotEmpty()) add(categories.joinToString(", "))
    }
    ListItem(
        headlineContent = { Text(entry.description, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        supportingContent = if (details.isEmpty() && entry.tags.isEmpty()) null else {
            @Composable {
                Column {
                    if (details.isNotEmpty()) Text(details.joinToString(" · "), maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (entry.tags.isNotEmpty()) {
                        Text(entry.tags.joinToString("  ") { "#$it" }, color = MaterialTheme.colorScheme.tertiary)
                    }
                }
            }
        },
        trailingContent = { AmountText(entry.totalCents, entry.currency, entry.kind) },
        modifier = Modifier.clickable(onClick = onClick),
    )
}

@Composable
private fun TransferItem(entry: TransferEntry, onClick: () -> Unit) {
    val amount = if (entry.fromCurrency == entry.toCurrency) {
        Money.format(entry.amountFromCents, entry.fromCurrency)
    } else {
        "${Money.format(entry.amountFromCents, entry.fromCurrency)} → ${Money.format(entry.amountToCents, entry.toCurrency)}"
    }
    ListItem(
        headlineContent = { Text(entry.description, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        supportingContent = { Text("Przelew: ${entry.fromName} → ${entry.toName}") },
        trailingContent = { Text(amount, style = MaterialTheme.typography.bodyLarge) },
        modifier = Modifier.clickable(onClick = onClick),
    )
}
