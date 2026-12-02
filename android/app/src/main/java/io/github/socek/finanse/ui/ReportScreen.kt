@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)

package io.github.socek.finanse.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import io.github.socek.finanse.data.CategoryAmount
import io.github.socek.finanse.data.EXPENSE
import io.github.socek.finanse.data.INCOME
import io.github.socek.finanse.data.Money

@Composable
fun ReportScreen(app: AppState) {
    val currencies = rememberLoaded(app) { app.repo.currencies() }
    val currency = app.reportCurrency?.takeIf { currencies?.contains(it) == true } ?: currencies?.firstOrNull()
    val month = app.month
    val report = rememberLoaded(app, currency, month) { currency?.let { app.repo.report(it, month) } }

    Scaffold(
        topBar = { MainTopBar(app, "Raport") },
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(bottom = 16.dp),
        ) {
            MonthSwitcher(month, { app.month = it })
            if (currencies != null && currencies.size > 1) {
                Row(
                    Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    currencies.forEach {
                        FilterChip(selected = it == currency, onClick = { app.reportCurrency = it }, label = { Text(it) })
                    }
                }
            }
            if (currencies?.isEmpty() == true) {
                EmptyState("Dodaj portfel, żeby zobaczyć raport.")
                return@Column
            }
            if (report == null || report.currency != currency) return@Column

            Card(Modifier.fillMaxWidth().padding(16.dp)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    SummaryLine(app, "Przychody", report.incomeCents, report.currency, INCOME)
                    SummaryLine(app, "Wydatki", report.expenseCents, report.currency, EXPENSE)
                    val balance = report.incomeCents - report.expenseCents
                    SummaryLine(
                        app, "Bilans", Math.abs(balance), report.currency,
                        if (balance < 0) EXPENSE else if (balance > 0) INCOME else null,
                        copied = balance,
                    )
                }
            }
            Text(
                "Przytrzymaj kwotę, żeby ją skopiować. Transakcje pożyczek się tu nie liczą.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp),
            )

            SectionTitle("Wydatki według kategorii")
            if (report.expenses.isEmpty()) EmptyState("Brak wydatków w tym miesiącu.")
            val maxExpense = report.expenses.maxOfOrNull { it.cents } ?: 0L
            report.expenses.forEach { CategoryBar(app, it, report.currency, maxExpense, LocalAmountColors.current.expense) }

            SectionTitle("Przychody według kategorii")
            if (report.incomes.isEmpty()) EmptyState("Brak przychodów w tym miesiącu.")
            val maxIncome = report.incomes.maxOfOrNull { it.cents } ?: 0L
            report.incomes.forEach { CategoryBar(app, it, report.currency, maxIncome, LocalAmountColors.current.income) }
        }
    }
}

/** Przytrzymanie kopiuje samą liczbę, bez spacji i waluty (np. 1234,56), jak na komputerze. */
@Composable
private fun Modifier.copyAmount(app: AppState, cents: Long): Modifier {
    val clipboard = LocalClipboardManager.current
    return combinedClickable(onClick = {}, onLongClick = {
        val text = Money.formatInput(cents)
        clipboard.setText(AnnotatedString(text))
        app.message = "Skopiowano $text"
    })
}

@Composable
private fun SummaryLine(app: AppState, label: String, cents: Long, currency: String, kind: String?, copied: Long = cents) {
    Row(Modifier.copyAmount(app, copied), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        AmountText(cents, currency, kind)
    }
}

/** Kategoria z paskiem: względem budżetu, jeśli go ma, albo względem największej kategorii. */
@Composable
private fun CategoryBar(app: AppState, item: CategoryAmount, currency: String, max: Long, color: Color) {
    val colors = LocalAmountColors.current
    val budget = item.budgetCents
    val progress = when {
        budget != null && budget > 0 -> item.cents.toFloat() / budget
        max > 0 -> item.cents.toFloat() / max
        else -> 0f
    }
    val over = budget != null && item.cents > budget
    Column(Modifier.fillMaxWidth().copyAmount(app, item.cents).padding(horizontal = 16.dp, vertical = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(item.name, modifier = Modifier.weight(1f))
            Text(Money.format(item.cents, currency), style = MaterialTheme.typography.bodyMedium)
        }
        LinearProgressIndicator(
            progress = { progress.coerceIn(0f, 1f) },
            color = if (over) colors.expense else if (budget != null) colors.income else color,
            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        )
        if (budget != null) {
            val left = budget - item.cents
            Text(
                if (left >= 0) "Budżet ${Money.format(budget, currency)} · zostało ${Money.format(left, currency)}"
                else "Budżet ${Money.format(budget, currency)} · przekroczony o ${Money.format(-left, currency)}",
                style = MaterialTheme.typography.bodySmall,
                color = if (over) colors.expense else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
