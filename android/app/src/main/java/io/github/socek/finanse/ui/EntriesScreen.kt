@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)

package io.github.socek.finanse.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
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
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import io.github.socek.finanse.data.Entry
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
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
    val scope = rememberCoroutineScope()

    // Zaznaczone operacje, np. "tx-12" i "tr-3"; zaznaczenie znika po zmianie listy.
    var marked by remember(list) { mutableStateOf(emptySet<String>()) }
    var confirmDelete by remember { mutableStateOf(false) }
    val allEntries = list?.days.orEmpty().flatMap { it.entries }
    val markedEntries = allEntries.filter { entryKey(it) in marked }
    fun toggle(entry: Entry) {
        val key = entryKey(entry)
        marked = if (key in marked) marked - key else marked + key
    }
    BackHandler(enabled = marked.isNotEmpty()) { marked = emptySet() }

    Scaffold(
        topBar = {
            if (marked.isEmpty()) {
                MainTopBar(app, "Operacje") {
                    val payments = pendingPayments()
                    IconButton(onClick = { app.open(Screen.Inbox) }) {
                        if (payments > 0) {
                            BadgedBox(badge = { Badge { Text(payments.toString()) } }) {
                                Icon(Icons.Filled.Notifications, contentDescription = "Płatności z powiadomień")
                            }
                        } else {
                            Icon(Icons.Filled.Notifications, contentDescription = "Płatności z powiadomień")
                        }
                    }
                    IconButton(onClick = {
                        searching = !searching
                        if (!searching) app.search = ""
                    }) { Icon(if (searching) Icons.Filled.Clear else Icons.Filled.Search, contentDescription = "Szukaj") }
                }
            } else {
                TopAppBar(
                    title = { Text("Zaznaczone: ${marked.size}") },
                    navigationIcon = {
                        IconButton(onClick = { marked = emptySet() }) { Icon(Icons.Filled.Close, contentDescription = "Odznacz") }
                    },
                    actions = {
                        IconButton(onClick = { confirmDelete = true }) { Icon(Icons.Filled.Delete, contentDescription = "Usuń zaznaczone") }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
                )
            }
        },
        bottomBar = {
            if (markedEntries.isNotEmpty()) {
                Surface(color = MaterialTheme.colorScheme.secondaryContainer) {
                    Text(
                        "Suma: " + signedTotals(selectionTotals(markedEntries, shownIds.toSet())),
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.fillMaxWidth().padding(16.dp),
                    )
                }
            }
        },
        floatingActionButton = {
            if (!wallets.isNullOrEmpty() && marked.isEmpty()) {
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
                                    .combinedClickable(
                                        onClick = {},
                                        // Przytrzymanie dnia zaznacza wszystkie jego operacje.
                                        onLongClick = { marked = marked + day.entries.map { entryKey(it) } },
                                    )
                                    .background(MaterialTheme.colorScheme.surfaceContainer)
                                    .padding(horizontal = 16.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(formatDay(day.date), style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
                                Totals(day.income, day.expense, compact = true)
                            }
                        }
                        items(day.entries, key = { entry -> (if (entry is TransferEntry) "tr-" else "tx-") + entry.id }) { entry ->
                            val isMarked = entryKey(entry) in marked
                            val modifier = Modifier
                                .combinedClickable(
                                    onClick = {
                                        when {
                                            marked.isNotEmpty() -> toggle(entry)
                                            entry is TransactionEntry -> app.open(Screen.Transaction(id = entry.id))
                                            else -> app.open(Screen.Transfer(id = entry.id))
                                        }
                                    },
                                    onLongClick = { toggle(entry) },
                                )
                                .background(if (isMarked) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
                            when (entry) {
                                is TransactionEntry -> TransactionItem(entry, showWallet = shownIds.size > 1, modifier)
                                is TransferEntry -> TransferItem(entry, modifier)
                            }
                        }
                    }
                }
            }
        }
    }

    if (confirmDelete) {
        val count = markedEntries.size
        ConfirmDialog(
            title = "Usunąć zaznaczone operacje?",
            text = "Zaznaczone operacje znikną razem z produktami: $count.",
            confirm = "Usuń",
            onConfirm = {
                val transactions = markedEntries.filterIsInstance<TransactionEntry>().map { it.id }
                val transfers = markedEntries.filterIsInstance<TransferEntry>().map { it.id }
                scope.launch {
                    val errors = attempt { app.repo.deleteEntries(transactions, transfers) }
                    if (errors.isEmpty()) {
                        marked = emptySet()
                        app.changed()
                        app.message = "Usunięto operacje: $count."
                    } else {
                        app.message = errors.joinToString("\n")
                    }
                }
            },
            onDismiss = { confirmDelete = false },
        )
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
private fun TransactionItem(entry: TransactionEntry, showWallet: Boolean, modifier: Modifier) {
    val details = buildList {
        if (showWallet) add(entry.walletName)
        val products = entry.products.map { it.name }.filter { it != entry.description }
        if (products.isNotEmpty()) add(products.joinToString(", "))
        val categories = entry.products.mapNotNull { it.categoryName }.distinct()
        if (categories.isNotEmpty()) add(categories.joinToString(", "))
        entry.loanPerson?.let { add("pożyczka: $it") }
        if (entry.toComplete) add("do wypełnienia")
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
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = modifier,
    )
}

@Composable
private fun TransferItem(entry: TransferEntry, modifier: Modifier) {
    val amount = if (entry.fromCurrency == entry.toCurrency) {
        Money.format(entry.amountFromCents, entry.fromCurrency)
    } else {
        "${Money.format(entry.amountFromCents, entry.fromCurrency)} → ${Money.format(entry.amountToCents, entry.toCurrency)}"
    }
    ListItem(
        headlineContent = { Text(entry.description, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        supportingContent = { Text("Przelew: ${entry.fromName} → ${entry.toName}") },
        trailingContent = { Text(amount, style = MaterialTheme.typography.bodyLarge) },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = modifier,
    )
}

private fun entryKey(entry: Entry): String = (if (entry is TransferEntry) "tr-" else "tx-") + entry.id

/**
 * Suma zaznaczonych operacji według walut, ze znakiem jak na listach: wydatek na minus,
 * przelew na minus z portfela źródłowego i na plus w docelowym, jeśli są na liście.
 */
private fun selectionTotals(entries: List<Entry>, walletIds: Set<Long>): Map<String, Long> {
    val totals = mutableMapOf<String, Long>()
    fun add(currency: String, cents: Long) {
        totals[currency] = (totals[currency] ?: 0L) + cents
    }
    for (entry in entries) {
        when (entry) {
            is TransactionEntry -> add(entry.currency, if (entry.kind == INCOME) entry.totalCents else -entry.totalCents)
            is TransferEntry -> {
                if (entry.fromId in walletIds) add(entry.fromCurrency, -entry.amountFromCents)
                if (entry.toId in walletIds) add(entry.toCurrency, entry.amountToCents)
            }
        }
    }
    return totals
}

/** Sumy ze znakiem, np. "−12,00 PLN, +5,00 EUR". */
private fun signedTotals(totals: Map<String, Long>): String {
    if (totals.isEmpty()) return "0,00"
    return totals.toSortedMap().entries.joinToString(", ") { (currency, cents) ->
        val sign = if (cents < 0) "−" else if (cents > 0) "+" else ""
        sign + Money.format(Math.abs(cents), currency)
    }
}
