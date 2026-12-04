@file:OptIn(ExperimentalMaterial3Api::class)

package io.github.socek.finanse.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.RemoveCircleOutline
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import io.github.socek.finanse.data.Category
import io.github.socek.finanse.data.EXPENSE
import io.github.socek.finanse.data.INCOME
import io.github.socek.finanse.data.Loan
import io.github.socek.finanse.data.Loans
import io.github.socek.finanse.data.Money
import io.github.socek.finanse.data.ProductRow
import io.github.socek.finanse.data.TransactionDraft
import io.github.socek.finanse.data.VAT_RATES
import io.github.socek.finanse.data.Wallet
import io.github.socek.finanse.notifications.Inbox
import io.github.socek.finanse.notifications.InboxItem
import io.github.socek.finanse.notifications.sourceName
import androidx.compose.ui.platform.LocalContext
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate

private data class TransactionForm(
    val draft: TransactionDraft,
    val wallets: List<Wallet>,
    val categories: List<Category>,
    val suggestions: List<ProductRow>,
    val loan: Loan? = null,
    val loans: List<Loan> = emptyList(),
    val notification: InboxItem? = null,
    val similar: List<String> = emptyList(),
)

@Composable
fun TransactionScreen(app: AppState, screen: Screen.Transaction) {
    val scope = rememberCoroutineScope()
    var form by remember { mutableStateOf<TransactionForm?>(null) }
    var errors by remember { mutableStateOf(emptyList<String>()) }
    var confirmDelete by remember { mutableStateOf(false) }
    val scroll = rememberScrollState()

    val inbox = Inbox.get(LocalContext.current)
    LaunchedEffect(Unit) {
        form = withContext(Dispatchers.IO) {
            val repo = app.repo
            val wallets = repo.wallets()
            val today = LocalDate.now().toString()
            val notification = screen.notificationId?.let { inbox.item(it) }
            val notificationDate = notification?.let {
                Instant.ofEpochMilli(it.postedAt).atZone(ZoneId.systemDefault()).toLocalDate().toString()
            }
            val draft = when {
                notification != null -> repo.notificationDraft(
                    notification.merchant, notification.title.ifBlank { sourceName(notification.source) },
                    notification.cents, notification.currency, notification.kind, notificationDate!!,
                    inbox.walletFor(notification.source, notification.currency),
                )
                screen.id != null -> repo.transactionDraft(screen.id)
                screen.recurringId != null -> repo.paymentDraft(screen.recurringId)
                screen.copyOf != null -> repo.transactionDraft(screen.copyOf)?.copy(date = today)
                else -> null
            } ?: TransactionDraft(
                walletId = screen.walletId ?: wallets.firstOrNull()?.id,
                kind = screen.kind,
                date = today,
                description = "",
                rows = listOf(ProductRow()),
                tags = "",
            )
            TransactionForm(
                draft, wallets, repo.categories(), repo.productSuggestions(),
                loan = screen.id?.let { app.loans.loanOfTransaction(it) },
                loans = if (screen.id != null) app.loans.loans() else emptyList(),
                notification = notification,
                similar = notification?.let {
                    repo.similarTransactions(it.cents, it.currency, it.kind, notificationDate!!)
                }.orEmpty(),
            )
        }
    }

    val title = when {
        screen.recurringId != null -> "Płatność cykliczna"
        screen.notificationId != null -> "Płatność z powiadomienia"
        screen.id != null -> "Edycja transakcji"
        form?.draft?.kind == INCOME -> "Nowy przychód"
        else -> "Nowy wydatek"
    }

    fun save() {
        val current = form ?: return
        scope.launch {
            errors = attempt {
                when {
                    screen.id != null -> app.repo.updateTransaction(screen.id, current.draft)
                    screen.recurringId != null -> app.repo.payRecurring(screen.recurringId, current.draft)
                    else -> {
                        val created = app.repo.createTransaction(current.draft)
                        current.notification?.let { item ->
                            inbox.markAdded(item.id, created)
                            current.draft.walletId?.let { inbox.rememberWallet(item.source, item.currency, it) }
                        }
                    }
                }
            }
            if (errors.isEmpty()) {
                app.changed()
                app.back()
                app.message = "Zapisano transakcję."
            } else {
                scroll.animateScrollTo(0)
            }
        }
    }

    Scaffold(
        topBar = {
            BackTopBar(app, title) {
                if (screen.id != null) {
                    IconButton(onClick = {
                        app.back()
                        app.open(Screen.Transaction(copyOf = screen.id))
                    }) { Icon(Icons.Filled.ContentCopy, contentDescription = "Duplikuj") }
                    IconButton(onClick = { confirmDelete = true }) { Icon(Icons.Filled.Delete, contentDescription = "Usuń") }
                }
                IconButton(onClick = ::save) { Icon(Icons.Filled.Check, contentDescription = "Zapisz") }
            }
        },
    ) { padding ->
        val current = form
        if (current == null) {
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            return@Scaffold
        }
        val draft = current.draft
        fun update(change: (TransactionDraft) -> TransactionDraft) {
            form = current.copy(draft = change(draft))
        }
        val wallet = current.wallets.firstOrNull { it.id == draft.walletId }

        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .imePadding()
                .verticalScroll(scroll)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            ErrorBox(errors)
            current.notification?.let { item -> NotificationCard(item, current.similar) }
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                listOf(EXPENSE to "Wydatek", INCOME to "Przychód").forEachIndexed { index, (kind, label) ->
                    SegmentedButton(
                        selected = draft.kind == kind,
                        onClick = { update { it.copy(kind = kind) } },
                        shape = SegmentedButtonDefaults.itemShape(index, 2),
                    ) { Text(label) }
                }
            }
            SelectField(
                label = "Portfel",
                options = current.wallets,
                selected = wallet,
                text = { "${it.name} (${it.currency})" },
                onSelect = { selected -> update { it.copy(walletId = selected.id) } },
                enabled = screen.id == null && screen.recurringId == null,
                modifier = Modifier.fillMaxWidth(),
            )
            DateField("Data", draft.date, { date -> update { it.copy(date = date) } }, Modifier.fillMaxWidth())
            OutlinedTextField(
                draft.description,
                { text -> update { it.copy(description = text) } },
                label = { Text("Opis, np. sklep") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                draft.tags,
                { text -> update { it.copy(tags = text) } },
                label = { Text("Tagi po przecinku") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )

            if (screen.id != null) {
                LoanLink(
                    app = app,
                    transactionId = screen.id,
                    loan = current.loan,
                    candidates = current.loans.filter { it.currency == wallet?.currency },
                    onChange = { loan -> form = current.copy(loan = loan) },
                )
            }

            Text("Produkty", style = MaterialTheme.typography.titleMedium)
            draft.rows.forEachIndexed { index, row ->
                ProductEditor(
                    number = index + 1,
                    row = row,
                    categories = current.categories,
                    suggestions = current.suggestions,
                    hasVat = wallet?.hasVat == true,
                    onChange = { changed -> update { it.copy(rows = it.rows.toMutableList().also { rows -> rows[index] = changed }) } },
                    onRemove = if (draft.rows.size > 1) {
                        { update { it.copy(rows = it.rows.filterIndexed { i, _ -> i != index }) } }
                    } else null,
                )
            }
            OutlinedButton(onClick = { update { it.copy(rows = it.rows + ProductRow()) } }, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Filled.Add, null)
                Text("Dodaj produkt", Modifier.padding(start = 8.dp))
            }
            val total = draft.rows.sumOf { rowCents(it) ?: 0L }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Razem", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                AmountText(total, wallet?.currency.orEmpty(), draft.kind)
            }
            Button(onClick = ::save, modifier = Modifier.fillMaxWidth()) {
                Text(if (screen.recurringId != null) "Zapłać" else "Zapisz")
            }
        }
    }

    if (confirmDelete && screen.id != null) {
        ConfirmDialog(
            title = "Usunąć transakcję?",
            text = "Transakcja zniknie razem z produktami.",
            confirm = "Usuń",
            onConfirm = {
                scope.launch {
                    errors = attempt { app.repo.deleteTransaction(screen.id) }
                    if (errors.isEmpty()) {
                        app.changed()
                        app.back()
                        app.message = "Usunięto transakcję."
                    }
                }
            },
            onDismiss = { confirmDelete = false },
        )
    }
}

/** Treść powiadomienia, z którego powstaje transakcja, i podobne transakcje już zapisane. */
@Composable
private fun NotificationCard(item: InboxItem, similar: List<String>) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("${sourceName(item.source)}: ${item.title}", style = MaterialTheme.typography.labelLarge)
            if (item.text.isNotBlank()) Text(item.text, style = MaterialTheme.typography.bodySmall)
            if (similar.isNotEmpty()) {
                Text(
                    "Możliwy duplikat, ta sama kwota: " + similar.joinToString(", "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

/** Powiązanie transakcji z pożyczką: pokazuje je albo pozwala połączyć i odłączyć. */
@Composable
private fun LoanLink(app: AppState, transactionId: Long, loan: Loan?, candidates: List<Loan>, onChange: (Loan?) -> Unit) {
    val scope = rememberCoroutineScope()
    if (loan != null) {
        Card(Modifier.fillMaxWidth()) {
            Row(Modifier.padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Pożyczka: ${loan.person} (${Loans.directionName(loan.direction).lowercase()})",
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = { app.open(Screen.Loan(loan.id)) }) { Text("Otwórz") }
                TextButton(onClick = {
                    scope.launch {
                        val errors = attempt { app.loans.unlink(transactionId) }
                        if (errors.isEmpty()) {
                            app.changed()
                            onChange(null)
                            app.message = "Odłączono od pożyczki."
                        } else {
                            app.message = errors.joinToString("\n")
                        }
                    }
                }) { Text("Odłącz") }
            }
        }
    } else if (candidates.isNotEmpty()) {
        SelectField(
            label = "Połącz z pożyczką",
            options = candidates,
            selected = null,
            text = { "${it.person} (${Loans.directionName(it.direction).lowercase()})" },
            onSelect = { chosen ->
                scope.launch {
                    val errors = attempt { app.loans.link(chosen.id, transactionId) }
                    if (errors.isEmpty()) {
                        app.changed()
                        onChange(chosen)
                        app.message = "Dodano do pożyczki „${chosen.person}”."
                    } else {
                        app.message = errors.joinToString("\n")
                    }
                }
            },
            modifier = Modifier.fillMaxWidth(),
            emptyText = "brak",
        )
    }
}

/** Wartość wiersza w groszach, tak jak zapisze ją walidacja; `null`, gdy pola są niepoprawne. */
private fun rowCents(row: ProductRow): Long? = try {
    if (row.total.isNotBlank()) {
        Money.toCents(Money.parsePrecise(row.total))
    } else {
        Money.toCents(Money.lineTotal(Money.parseQuantity(row.quantity), Money.parsePrecise(row.price)))
    }
} catch (_: NumberFormatException) {
    null
}

private fun linePlaceholder(row: ProductRow): String = try {
    Money.formatPreciseInput(Money.lineTotal(Money.parseQuantity(row.quantity), Money.parsePrecise(row.price)))
} catch (_: NumberFormatException) {
    ""
}

@Composable
private fun ProductEditor(
    number: Int,
    row: ProductRow,
    categories: List<Category>,
    suggestions: List<ProductRow>,
    hasVat: Boolean,
    onChange: (ProductRow) -> Unit,
    onRemove: (() -> Unit)?,
) {
    var typing by remember { mutableStateOf(false) }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    row.name,
                    {
                        typing = true
                        onChange(row.copy(name = it))
                    },
                    label = { Text("Produkt $number") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                    modifier = Modifier.weight(1f),
                )
                if (onRemove != null) {
                    IconButton(onClick = onRemove) { Icon(Icons.Filled.RemoveCircleOutline, contentDescription = "Usuń produkt") }
                }
            }
            val needle = row.name.trim().lowercase()
            val matches = if (!typing || needle.length < 2) emptyList() else suggestions
                .filter { needle in it.name.lowercase() && it.name.lowercase() != needle }
                .sortedBy { !it.name.lowercase().startsWith(needle) }
                .take(6)
            if (matches.isNotEmpty()) {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    matches.forEach { suggestion ->
                        SuggestionChip(
                            onClick = {
                                typing = false
                                onChange(
                                    row.copy(
                                        name = suggestion.name,
                                        categoryId = row.categoryId ?: suggestion.categoryId?.takeIf { id -> categories.any { it.id == id } },
                                        price = row.price.ifBlank { suggestion.price },
                                        vatRate = row.vatRate ?: suggestion.vatRate,
                                    ),
                                )
                            },
                            label = { Text(suggestion.name) },
                        )
                    }
                }
            }
            SelectField(
                label = "Kategoria",
                options = listOf<Category?>(null) + categories,
                selected = categories.firstOrNull { it.id == row.categoryId },
                text = { it?.name ?: "Bez kategorii" },
                onSelect = { onChange(row.copy(categoryId = it?.id)) },
                emptyText = "Bez kategorii",
                modifier = Modifier.fillMaxWidth(),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val decimal = KeyboardOptions(keyboardType = KeyboardType.Decimal)
                OutlinedTextField(
                    row.quantity, { onChange(row.copy(quantity = it)) }, label = { Text("Ilość") },
                    singleLine = true, keyboardOptions = decimal, modifier = Modifier.weight(0.7f),
                )
                OutlinedTextField(
                    row.price, { onChange(row.copy(price = it)) }, label = { Text("Cena") },
                    singleLine = true, keyboardOptions = decimal, modifier = Modifier.weight(1f),
                )
                OutlinedTextField(
                    row.total, { onChange(row.copy(total = it)) }, label = { Text("Wartość") },
                    placeholder = { Text(linePlaceholder(row)) },
                    singleLine = true, keyboardOptions = decimal, modifier = Modifier.weight(1f),
                )
            }
            if (hasVat) {
                SelectField(
                    label = "Stawka VAT",
                    options = listOf<Int?>(null) + VAT_RATES,
                    selected = row.vatRate,
                    text = { if (it == null) "bez stawki" else "$it%" },
                    onSelect = { onChange(row.copy(vatRate = it)) },
                    emptyText = "bez stawki",
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}
