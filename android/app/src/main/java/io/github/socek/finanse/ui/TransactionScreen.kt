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
import androidx.compose.material3.Switch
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
import io.github.socek.finanse.data.REPAYMENT
import io.github.socek.finanse.data.Recurring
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
    val loans: List<Loan> = emptyList(),
    val loanOption: LoanOption = NO_LOAN,
    val newLoanPerson: String = "",
    val originalLoanId: Long? = null,
    val notification: InboxItem? = null,
    /** Wersja formularza przed wyborem transakcji cyklicznej, do której wraca „Bez połączenia”. */
    val notificationDraft: TransactionDraft? = null,
    val recurring: List<Recurring> = emptyList(),
    val linked: Recurring? = null,
    val similar: List<String> = emptyList(),
)

/** Wybór pożyczki dla transakcji: żadna, istniejąca (`loan`) albo nowa (`isNew`). */
private data class LoanOption(val loan: Loan? = null, val isNew: Boolean = false) {
    val label: String
        get() = when {
            isNew -> "Nowa pożyczka…"
            loan == null -> "Nie dotyczy pożyczki"
            else -> "${loan.person} (${Loans.directionName(loan.direction).lowercase()}) · zostało " +
                Money.format(loan.outstandingCents, loan.currency)
        }
}

private val NO_LOAN = LoanOption()
private val NEW_LOAN = LoanOption(isNew = true)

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
            val loans = app.loans.loans()
            val currentLoan = screen.id?.let { app.loans.loanOfTransaction(it) }
            TransactionForm(
                draft, wallets, repo.categories(), repo.productSuggestions(),
                loans = loans,
                loanOption = currentLoan?.let { current -> LoanOption(loans.firstOrNull { it.id == current.id } ?: current) }
                    ?: NO_LOAN,
                originalLoanId = currentLoan?.id,
                notification = notification,
                notificationDraft = draft.takeIf { notification != null },
                recurring = if (notification != null) {
                    repo.recurring().filter { !it.suspended && !it.finished && it.nextDueOn != null }
                } else emptyList(),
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
                if (current.loanOption.isNew) app.loans.validatePerson(current.newLoanPerson) // przed zapisem transakcji
                val transactionId = when {
                    screen.id != null -> {
                        app.repo.updateTransaction(screen.id, current.draft)
                        screen.id
                    }
                    screen.recurringId != null -> app.repo.payRecurring(screen.recurringId, current.draft)
                    else -> {
                        val created = current.linked?.let { app.repo.payRecurring(it.id, current.draft) }
                            ?: app.repo.createTransaction(current.draft)
                        current.notification?.let { item ->
                            inbox.markAdded(item.id, created)
                            current.draft.walletId?.let { inbox.rememberWallet(item.source, item.currency, it) }
                        }
                        created
                    }
                }
                val option = current.loanOption
                if (option.isNew) {
                    app.loans.setTransactionLoan(transactionId, null, current.newLoanPerson)
                } else if (option.loan?.id != current.originalLoanId) {
                    app.loans.setTransactionLoan(transactionId, option.loan?.id, null)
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
                onSelect = { selected ->
                    // Pożyczka musi być w walucie portfela, więc inna wybrana wraca do „bez pożyczki”.
                    val keep = current.loanOption.loan?.let { it.currency == selected.currency } ?: true
                    form = current.copy(
                        draft = draft.copy(walletId = selected.id),
                        loanOption = if (keep) current.loanOption else NO_LOAN,
                    )
                },
                enabled = screen.id == null && screen.recurringId == null && current.linked == null,
                modifier = Modifier.fillMaxWidth(),
            )
            if (current.notification != null) {
                RecurringPicker(
                    options = current.recurring.filter { it.kind == draft.kind && it.currency == current.notification.currency },
                    selected = current.linked,
                    onSelect = { item ->
                        val base = current.notificationDraft ?: draft
                        form = if (item == null) {
                            current.copy(linked = null, draft = base.copy(toComplete = draft.toComplete))
                        } else {
                            current.copy(linked = item, loanOption = NO_LOAN, draft = linkedDraft(base, item, app.repo.paymentDraft(item.id), draft.toComplete))
                        }
                    },
                )
            }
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

            if (screen.recurringId == null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Do wypełnienia", style = MaterialTheme.typography.bodyLarge)
                        Text(
                            "Oznacz, żeby uzupełnić szczegóły później na komputerze.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(draft.toComplete, { checked -> update { it.copy(toComplete = checked) } })
                }
            }

            LoanPicker(
                app = app,
                options = listOf(NO_LOAN) +
                    current.loans.filter { it.currency == wallet?.currency }.map { LoanOption(it) } + NEW_LOAN,
                selected = current.loanOption,
                person = current.newLoanPerson,
                kind = draft.kind,
                onSelect = { option -> form = current.copy(loanOption = option) },
                onPerson = { text -> form = current.copy(newLoanPerson = text) },
            )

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

/** Pole „Pożyczka”: transakcja zostaje pozycją pożyczki albo zakłada nową; zapis z całą transakcją. */
@Composable
private fun LoanPicker(
    app: AppState,
    options: List<LoanOption>,
    selected: LoanOption,
    person: String,
    kind: String,
    onSelect: (LoanOption) -> Unit,
    onPerson: (String) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        SelectField(
            label = "Pożyczka",
            options = options,
            selected = selected,
            text = { it.label },
            onSelect = onSelect,
            modifier = Modifier.fillMaxWidth(),
        )
        if (selected.isNew) {
            OutlinedTextField(
                person,
                onPerson,
                label = { Text("Osoba lub instytucja nowej pożyczki") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        val hint = when {
            selected.isNew ->
                (if (kind == EXPENSE) "Pożyczka udzielona" else "Pożyczka zaciągnięta") +
                    ": ta transakcja jest jej pierwszym pożyczeniem."
            selected.loan != null ->
                if (Loans.roleOf(selected.loan.direction, kind) == REPAYMENT) "Ta transakcja spłaca pożyczkę."
                else "Ta transakcja zwiększa pożyczkę."
            else -> null
        }
        if (hint != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(hint, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                if (selected.loan != null) {
                    TextButton(onClick = { app.open(Screen.Loan(selected.loan.id)) }) { Text("Otwórz") }
                }
            }
        }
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

/**
 * Formularz po wyborze transakcji cyklicznej: portfel i opis z szablonu. Kwotę podaje
 * powiadomienie; kategorię i nazwę produktu bierze się z szablonu, jeśli ma jeden produkt.
 * Szablon z kilkoma produktami wchodzi w całości, a użytkownik poprawia kwoty.
 */
private fun linkedDraft(base: TransactionDraft, item: Recurring, template: TransactionDraft?, toComplete: Boolean): TransactionDraft {
    template ?: return base.copy(walletId = item.walletId, description = item.description, toComplete = toComplete)
    val rows = if (template.rows.size == 1) {
        val row = template.rows.first()
        listOf(base.rows.first().copy(name = row.name.ifBlank { base.rows.first().name }, categoryId = row.categoryId ?: base.rows.first().categoryId, vatRate = row.vatRate))
    } else template.rows
    return base.copy(
        walletId = item.walletId,
        description = template.description,
        rows = rows,
        toComplete = toComplete,
    )
}

/** Wybór transakcji cyklicznej, którą ta płatność ma opłacić, żeby nie naciskać „Zapłać”. */
@Composable
private fun RecurringPicker(options: List<Recurring>, selected: Recurring?, onSelect: (Recurring?) -> Unit) {
    if (options.isEmpty() && selected == null) return
    val none = null as Recurring?
    SelectField(
        label = "Połącz z transakcją cykliczną",
        options = listOf(none) + options,
        selected = selected,
        text = { item ->
            if (item == null) "Bez połączenia"
            else "${item.description} · ${item.walletName}" + (item.nextDueOn?.let { " · termin $it" } ?: "")
        },
        onSelect = onSelect,
        modifier = Modifier.fillMaxWidth(),
        emptyText = "Bez połączenia",
    )
    if (selected != null) {
        Text(
            "Zapis opłaci tę transakcję cykliczną i przesunie jej termin.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
