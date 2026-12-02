@file:OptIn(ExperimentalMaterial3Api::class)

package io.github.socek.finanse.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Link
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.socek.finanse.data.BORROWED
import io.github.socek.finanse.data.LENT
import io.github.socek.finanse.data.LinkableTransaction
import io.github.socek.finanse.data.Loan
import io.github.socek.finanse.data.LoanItem
import io.github.socek.finanse.data.Loans
import io.github.socek.finanse.data.Money
import io.github.socek.finanse.data.PRINCIPAL
import io.github.socek.finanse.data.REPAYMENT
import io.github.socek.finanse.data.Wallet
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate

// ------------------------------------------------------------------ lista pożyczek

@Composable
fun LoansScreen(app: AppState) {
    val loans = rememberLoaded(app) { app.loans.loans() }
    Scaffold(
        topBar = { MainTopBar(app, "Pożyczki") },
        floatingActionButton = {
            FloatingActionButton(onClick = { app.open(Screen.LoanEdit()) }) {
                Icon(Icons.Filled.Add, contentDescription = "Nowa pożyczka")
            }
        },
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
    ) { padding ->
        if (loans == null) return@Scaffold
        if (loans.isEmpty()) {
            EmptyState(
                "Nie masz pożyczek.\nDodaj pożyczkę udzieloną komuś albo zaciągniętą przyciskiem +.",
                Modifier.padding(padding),
            )
            return@Scaffold
        }
        LazyColumn(
            Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 88.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(loans, key = { it.id }) { loan -> LoanCard(loan) { app.open(Screen.Loan(loan.id)) } }
            item(key = "totals") { LoanTotals(loans) }
        }
    }
}

@Composable
private fun LoanTotals(loans: List<Loan>) {
    fun totals(direction: String) = loans.filter { it.direction == direction && it.outstandingCents > 0 }
        .groupBy { it.currency }.mapValues { (_, list) -> list.sumOf { it.outstandingCents } }
    val lent = totals(LENT)
    val borrowed = totals(BORROWED)
    Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text("Zostało do spłaty", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
        Text("Tobie: " + if (lent.isEmpty()) "nic" else Money.formatTotals(lent))
        Text("Przez ciebie: " + if (borrowed.isEmpty()) "nic" else Money.formatTotals(borrowed))
    }
}

@Composable
private fun LoanCard(loan: Loan, onClick: () -> Unit) {
    val colors = LocalAmountColors.current
    val paid = loan.outstandingCents <= 0
    Card(Modifier.fillMaxWidth().clickable(onClick = onClick)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(loan.person, style = MaterialTheme.typography.titleMedium)
                    Text(
                        listOf(Loans.directionName(loan.direction), formatDate(loan.openedOn), loan.description)
                            .filter { it.isNotBlank() }.joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (paid) {
                    Text("spłacona", color = colors.income, style = MaterialTheme.typography.labelLarge)
                } else {
                    Text(
                        Money.format(loan.outstandingCents, loan.currency),
                        style = MaterialTheme.typography.titleMedium,
                        color = if (loan.lent) colors.income else colors.expense,
                    )
                }
            }
            LoanProgress(loan)
        }
    }
}

@Composable
private fun LoanProgress(loan: Loan) {
    val progress = if (loan.principalCents > 0) loan.repaidCents.toFloat() / loan.principalCents else 0f
    LinearProgressIndicator(progress = { progress.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
    Text(
        "Pożyczono ${Money.format(loan.principalCents, loan.currency)} · spłacono ${Money.format(loan.repaidCents, loan.currency)}",
        style = MaterialTheme.typography.bodySmall,
    )
}

// ------------------------------------------------------------------ szczegóły pożyczki

private data class LoanDetails(val loan: Loan, val items: List<LoanItem>)

@Composable
fun LoanScreen(app: AppState, screen: Screen.Loan) {
    val scope = rememberCoroutineScope()
    val details = rememberLoaded(app) {
        app.loans.loan(screen.id)?.let { LoanDetails(it, app.loans.items(screen.id)) }
    }
    var confirmDelete by remember { mutableStateOf(false) }
    var linking by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            BackTopBar(app, details?.loan?.person ?: "Pożyczka") {
                IconButton(onClick = { linking = true }) { Icon(Icons.Filled.Link, contentDescription = "Połącz transakcje") }
                IconButton(onClick = { app.open(Screen.LoanEdit(id = screen.id)) }) {
                    Icon(Icons.Filled.Edit, contentDescription = "Edytuj pożyczkę")
                }
                IconButton(onClick = { confirmDelete = true }) { Icon(Icons.Filled.Delete, contentDescription = "Usuń pożyczkę") }
            }
        },
    ) { padding ->
        val current = details ?: return@Scaffold
        val loan = current.loan
        val colors = LocalAmountColors.current
        LazyColumn(Modifier.fillMaxSize().padding(padding), contentPadding = PaddingValues(bottom = 24.dp)) {
            item(key = "header") {
                Card(Modifier.fillMaxWidth().padding(16.dp)) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            "${Loans.directionName(loan.direction)} · od ${formatDate(loan.openedOn)}",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        if (loan.description.isNotBlank()) Text(loan.description)
                        Text(
                            if (loan.outstandingCents > 0) "Zostało ${Money.format(loan.outstandingCents, loan.currency)}"
                            else "Spłacona",
                            style = MaterialTheme.typography.headlineSmall,
                            color = if (loan.outstandingCents <= 0) colors.income else MaterialTheme.colorScheme.onSurface,
                        )
                        LoanProgress(loan)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
                            OutlinedButton(onClick = { app.open(Screen.LoanItem(loan.id, PRINCIPAL)) }) { Text("Pożycz więcej") }
                            Button(
                                onClick = { app.open(Screen.LoanItem(loan.id, REPAYMENT)) },
                                enabled = loan.outstandingCents > 0,
                            ) { Text("Spłać") }
                        }
                    }
                }
            }
            item(key = "title") { SectionTitle("Pozycje") }
            items(current.items, key = { it.id }) { item ->
                ListItem(
                    headlineContent = { Text(item.description.ifBlank { Loans.roleName(item.role) }, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    supportingContent = {
                        Text(
                            listOfNotNull(
                                formatDate(item.date),
                                Loans.roleName(item.role),
                                item.walletName ?: "poza portfelami",
                                "zostało ${Money.format(item.balanceCents, loan.currency)}",
                            ).joinToString(" · "),
                        )
                    },
                    trailingContent = {
                        val principal = item.role == PRINCIPAL
                        Text(
                            (if (principal) "+" else "−") + Money.format(item.amountCents, loan.currency),
                            color = if (principal) MaterialTheme.colorScheme.onSurface else colors.income,
                        )
                    },
                    modifier = Modifier.clickable {
                        if (item.transactionId != null) app.open(Screen.Transaction(id = item.transactionId))
                        else app.open(Screen.LoanItem(loan.id, item.role, item.id))
                    },
                )
                HorizontalDivider()
            }
        }
    }

    if (confirmDelete) {
        ConfirmDialog(
            title = "Usunąć pożyczkę?",
            text = "Znikną pożyczka i jej pozycje. Transakcje w portfelach zostaną.",
            confirm = "Usuń",
            onConfirm = {
                scope.launch {
                    val errors = attempt { app.loans.delete(screen.id) }
                    if (errors.isEmpty()) {
                        app.changed()
                        app.back()
                        app.message = "Usunięto pożyczkę."
                    } else {
                        app.message = errors.joinToString("\n")
                    }
                }
            },
            onDismiss = { confirmDelete = false },
        )
    }
    if (linking) LinkTransactionsDialog(app, screen.id) { linking = false }
}

/** Wybór istniejącej transakcji, która stanie się pozycją pożyczki. */
@Composable
private fun LinkTransactionsDialog(app: AppState, loanId: Long, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    val candidates = rememberLoaded(app, loanId) { app.loans.linkableTransactions(loanId) }
    var errors by remember { mutableStateOf(emptyList<String>()) }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Połącz transakcję") },
        text = {
            Column {
                ErrorBox(errors)
                when {
                    candidates == null -> CircularProgressIndicator()
                    candidates.isEmpty() -> Text("Nie ma transakcji w walucie pożyczki, które nie należą już do pożyczki.")
                    else -> LazyColumn(Modifier.heightIn(max = 420.dp)) {
                        items(candidates, key = { it.id }) { transaction ->
                            LinkableRow(transaction) {
                                scope.launch {
                                    errors = attempt { app.loans.link(loanId, transaction.id) }
                                    if (errors.isEmpty()) {
                                        app.changed()
                                        app.message = "Dodano „${transaction.description}” do pożyczki."
                                        onClose()
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Zamknij") } },
    )
}

@Composable
private fun LinkableRow(transaction: LinkableTransaction, onClick: () -> Unit) {
    ListItem(
        headlineContent = { Text(transaction.description, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        supportingContent = {
            Text("${formatDate(transaction.date)} · ${transaction.walletName} · jako ${Loans.roleName(transaction.role).lowercase()}")
        },
        trailingContent = { AmountText(transaction.totalCents, transaction.currency, transaction.kind, bold = false) },
        modifier = Modifier.clickable(onClick = onClick),
    )
}

// ------------------------------------------------------------------ nowa pożyczka i edycja

/** Pozycja wyboru portfela; `null` w `wallet` oznacza kwotę poza portfelami. */
private data class WalletChoice(val wallet: Wallet?) {
    val label: String get() = wallet?.let { "${it.name} (${it.currency})" } ?: "Poza portfelami"
}

@Composable
fun LoanEditScreen(app: AppState, screen: Screen.LoanEdit) {
    val scope = rememberCoroutineScope()
    var loaded by remember { mutableStateOf(false) }
    var wallets by remember { mutableStateOf(emptyList<Wallet>()) }
    var direction by remember { mutableStateOf(LENT) }
    var person by remember { mutableStateOf("") }
    var description by remember { mutableStateOf("") }
    var date by remember { mutableStateOf(LocalDate.now().toString()) }
    var amount by remember { mutableStateOf("") }
    var walletId by remember { mutableStateOf<Long?>(null) }
    var currency by remember { mutableStateOf("PLN") }
    var errors by remember { mutableStateOf(emptyList<String>()) }
    val editing = screen.id != null

    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            wallets = app.repo.wallets()
            val loan = screen.id?.let { app.loans.loan(it) }
            if (loan != null) {
                direction = loan.direction
                person = loan.person
                description = loan.description
                date = loan.openedOn
                currency = loan.currency
            } else {
                walletId = screen.walletId ?: wallets.firstOrNull()?.id
            }
            loaded = true
        }
    }

    fun save() {
        scope.launch {
            var newId: Long? = null
            errors = attempt {
                if (screen.id != null) {
                    app.loans.update(screen.id, person, description, date)
                } else {
                    newId = app.loans.create(direction, person, description, date, amount, walletId, currency)
                }
            }
            if (errors.isEmpty()) {
                app.changed()
                app.back()
                newId?.let { app.open(Screen.Loan(it)) }
                app.message = "Zapisano pożyczkę."
            }
        }
    }

    Scaffold(
        topBar = {
            BackTopBar(app, if (editing) "Edycja pożyczki" else "Nowa pożyczka") {
                IconButton(onClick = ::save) { Icon(Icons.Filled.Check, contentDescription = "Zapisz") }
            }
        },
    ) { padding ->
        if (!loaded) {
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            return@Scaffold
        }
        Column(
            Modifier.fillMaxSize().padding(padding).imePadding().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            ErrorBox(errors)
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                listOf(LENT to "Udzielam", BORROWED to "Zaciągam").forEachIndexed { index, (value, label) ->
                    SegmentedButton(
                        selected = direction == value,
                        onClick = { if (!editing) direction = value },
                        enabled = !editing,
                        shape = SegmentedButtonDefaults.itemShape(index, 2),
                    ) { Text(label) }
                }
            }
            OutlinedTextField(
                person, { person = it }, label = { Text(if (direction == LENT) "Komu" else "Od kogo") },
                singleLine = true, modifier = Modifier.fillMaxWidth(),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
            )
            OutlinedTextField(
                description, { description = it }, label = { Text("Opis (opcjonalnie)") },
                singleLine = true, modifier = Modifier.fillMaxWidth(),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
            )
            DateField("Data", date, { date = it }, Modifier.fillMaxWidth())
            if (!editing) {
                OutlinedTextField(
                    amount, { amount = it }, label = { Text("Kwota") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.fillMaxWidth(),
                )
                val choices = wallets.map { WalletChoice(it) } + WalletChoice(null)
                SelectField(
                    label = if (direction == LENT) "Z portfela" else "Do portfela",
                    options = choices,
                    selected = choices.firstOrNull { it.wallet?.id == walletId },
                    text = { it.label },
                    onSelect = { walletId = it.wallet?.id },
                    modifier = Modifier.fillMaxWidth(),
                )
                if (walletId == null) {
                    OutlinedTextField(
                        currency, { currency = it.uppercase().take(3) }, label = { Text("Waluta") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                Text(
                    "Z portfelem kwota staje się transakcją w nim. Transakcje pożyczek nie liczą się " +
                        "do przychodów, wydatków ani budżetów w raporcie.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                Text(
                    "Rodzaj i waluta pożyczki się nie zmieniają, a kwoty to jej pozycje.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Button(onClick = ::save, modifier = Modifier.fillMaxWidth()) { Text("Zapisz") }
        }
    }
}

// ------------------------------------------------------------------ pożyczenie i spłata

@Composable
fun LoanItemScreen(app: AppState, screen: Screen.LoanItem) {
    val scope = rememberCoroutineScope()
    var loan by remember { mutableStateOf<Loan?>(null) }
    var wallets by remember { mutableStateOf(emptyList<Wallet>()) }
    var role by remember { mutableStateOf(screen.role) }
    var date by remember { mutableStateOf(LocalDate.now().toString()) }
    var amount by remember { mutableStateOf("") }
    var description by remember { mutableStateOf("") }
    var walletId by remember { mutableStateOf<Long?>(null) }
    var editedCents by remember { mutableStateOf(0L) }
    var errors by remember { mutableStateOf(emptyList<String>()) }
    var confirmDelete by remember { mutableStateOf(false) }
    val editing = screen.itemId != null

    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            val current = app.loans.loan(screen.loanId)
            wallets = current?.let { found -> app.repo.wallets().filter { it.currency == found.currency } }.orEmpty()
            val item = screen.itemId?.let { app.loans.itemDraft(it) }
            if (item != null) {
                role = item.role
                date = item.date
                amount = Money.formatInput(item.amountCents)
                description = item.description
                editedCents = if (item.role == REPAYMENT) item.amountCents else -item.amountCents
            } else {
                walletId = wallets.firstOrNull()?.id
            }
            loan = current
        }
    }

    fun save() {
        scope.launch {
            errors = attempt {
                if (screen.itemId != null) app.loans.updateItem(screen.itemId, role, date, amount, description)
                else app.loans.addItem(screen.loanId, role, date, amount, description, walletId)
            }
            if (errors.isEmpty()) {
                app.changed()
                app.back()
                app.message = if (role == REPAYMENT) "Zapisano spłatę." else "Zapisano pożyczenie."
            }
        }
    }

    val title = when {
        editing -> "Edycja pozycji"
        role == REPAYMENT -> "Spłata"
        else -> "Pożycz więcej"
    }
    Scaffold(
        topBar = {
            BackTopBar(app, title) {
                if (editing) IconButton(onClick = { confirmDelete = true }) { Icon(Icons.Filled.Delete, contentDescription = "Usuń") }
                IconButton(onClick = ::save) { Icon(Icons.Filled.Check, contentDescription = "Zapisz") }
            }
        },
    ) { padding ->
        val current = loan
        if (current == null) {
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            return@Scaffold
        }
        // Przy edycji spłaty jej dotychczasowa kwota wraca do puli, którą można spłacić.
        val left = current.outstandingCents + editedCents
        Column(
            Modifier.fillMaxSize().padding(padding).imePadding().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            ErrorBox(errors)
            Text(
                "${current.person} · zostało ${Money.format(current.outstandingCents, current.currency)}",
                style = MaterialTheme.typography.titleMedium,
            )
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                listOf(PRINCIPAL to "Pożyczenie", REPAYMENT to "Spłata").forEachIndexed { index, (value, label) ->
                    SegmentedButton(
                        selected = role == value,
                        onClick = { role = value },
                        shape = SegmentedButtonDefaults.itemShape(index, 2),
                    ) { Text(label) }
                }
            }
            DateField("Data", date, { date = it }, Modifier.fillMaxWidth())
            OutlinedTextField(
                amount, { amount = it }, label = { Text("Kwota w ${current.currency}") }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.fillMaxWidth(),
            )
            if (role == REPAYMENT && left > 0) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(25, 50, 75, 100).forEach { percent ->
                        SuggestionChip(
                            onClick = { amount = Money.formatInput(left * percent / 100) },
                            label = { Text(if (percent == 100) "Całość" else "$percent%") },
                        )
                    }
                }
            }
            OutlinedTextField(
                description, { description = it }, label = { Text("Opis (opcjonalnie)") }, singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
            )
            if (!editing) {
                val choices = wallets.map { WalletChoice(it) } + WalletChoice(null)
                val giving = Loans.kindOf(current.direction, role) == io.github.socek.finanse.data.EXPENSE
                SelectField(
                    label = if (giving) "Z portfela" else "Do portfela",
                    options = choices,
                    selected = choices.firstOrNull { it.wallet?.id == walletId },
                    text = { it.label },
                    onSelect = { walletId = it.wallet?.id },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Button(onClick = ::save, modifier = Modifier.fillMaxWidth()) { Text("Zapisz") }
        }
    }

    if (confirmDelete && screen.itemId != null) {
        ConfirmDialog(
            title = "Usunąć pozycję?",
            text = "Pozycja zniknie z pożyczki.",
            confirm = "Usuń",
            onConfirm = {
                scope.launch {
                    errors = attempt { app.loans.deleteItem(screen.itemId) }
                    if (errors.isEmpty()) {
                        app.changed()
                        app.back()
                    }
                }
            },
            onDismiss = { confirmDelete = false },
        )
    }
}
