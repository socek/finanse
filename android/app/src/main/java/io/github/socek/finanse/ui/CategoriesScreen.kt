@file:OptIn(ExperimentalMaterial3Api::class)

package io.github.socek.finanse.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.socek.finanse.data.Category
import io.github.socek.finanse.data.Money
import kotlinx.coroutines.launch

private data class CategoryEdit(val category: Category?)

private data class CategoriesData(
    val categories: List<Category>,
    val budgets: Map<Long, Map<String, Long>>,
    val currencies: List<String>,
)

@Composable
fun CategoriesScreen(app: AppState) {
    val data = rememberLoaded(app) {
        CategoriesData(app.repo.categories(), app.repo.budgets(), app.repo.budgetCurrencies())
    }
    val categories = data?.categories
    var editing by remember { mutableStateOf<CategoryEdit?>(null) }

    Scaffold(
        topBar = { BackTopBar(app, "Kategorie") },
        floatingActionButton = {
            FloatingActionButton(onClick = { editing = CategoryEdit(null) }) {
                Icon(Icons.Filled.Add, contentDescription = "Dodaj kategorię")
            }
        },
    ) { padding ->
        if (data == null || categories == null) return@Scaffold
        if (categories.isEmpty()) {
            EmptyState("Brak kategorii.", Modifier.padding(padding))
            return@Scaffold
        }
        LazyColumn(Modifier.fillMaxSize().padding(padding), contentPadding = PaddingValues(bottom = 88.dp)) {
            items(categories, key = { it.id }) { category ->
                val uses = category.productCount + category.recurringCount
                val budget = data.budgets[category.id].orEmpty()
                ListItem(
                    headlineContent = { Text(category.name) },
                    supportingContent = { Text(if (uses == 0L) "nieużywana" else "produkty: $uses") },
                    trailingContent = {
                        if (budget.isNotEmpty()) {
                            Text("Budżet: " + Money.formatTotals(budget), style = MaterialTheme.typography.bodyMedium)
                        }
                    },
                    modifier = Modifier.clickable { editing = CategoryEdit(category) },
                )
            }
            item(key = "totals") {
                val totals = mutableMapOf<String, Long>()
                data.budgets.values.forEach { it.forEach { (currency, cents) -> totals[currency] = (totals[currency] ?: 0L) + cents } }
                Text(
                    if (totals.isEmpty()) "Żadna kategoria nie ma budżetu." else "Suma budżetów: " + Money.formatTotals(totals),
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.padding(16.dp),
                )
            }
        }
    }

    editing?.let { edit ->
        CategoryDialog(
            app,
            edit.category,
            data?.currencies.orEmpty(),
            edit.category?.let { data?.budgets?.get(it.id) }.orEmpty(),
        ) { editing = null }
    }
}

@Composable
private fun CategoryDialog(
    app: AppState,
    category: Category?,
    currencies: List<String>,
    budgets: Map<String, Long>,
    onClose: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf(category?.name ?: "") }
    var amounts by remember {
        mutableStateOf(currencies.associateWith { currency -> budgets[currency]?.let { Money.formatInput(it) } ?: "" })
    }
    var errors by remember { mutableStateOf(emptyList<String>()) }

    fun perform(action: () -> Unit) {
        scope.launch {
            errors = attempt(action)
            if (errors.isEmpty()) {
                app.changed()
                onClose()
            }
        }
    }

    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(if (category == null) "Nowa kategoria" else "Edycja kategorii") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ErrorBox(errors)
                OutlinedTextField(
                    name, { name = it }, label = { Text("Nazwa") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                )
                if (currencies.isNotEmpty()) {
                    Text("Miesięczny budżet (puste pole to brak limitu)", style = MaterialTheme.typography.bodySmall)
                }
                currencies.forEach { currency ->
                    OutlinedTextField(
                        amounts[currency].orEmpty(),
                        { amounts = amounts + (currency to it) },
                        label = { Text("Budżet w $currency") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    )
                }
                val reason = category?.deletionBlockReason.orEmpty()
                if (reason.isNotEmpty()) {
                    Text(reason, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        },
        confirmButton = { TextButton(onClick = { perform { app.repo.saveCategory(category?.id, name, amounts) } }) { Text("Zapisz") } },
        dismissButton = {
            Row {
                if (category != null && category.deletionBlockReason.isEmpty()) {
                    TextButton(onClick = { perform { app.repo.deleteCategory(category.id) } }) {
                        Text("Usuń", color = MaterialTheme.colorScheme.error)
                    }
                }
                TextButton(onClick = onClose) { Text("Anuluj") }
            }
        },
    )
}
