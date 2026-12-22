package io.github.socek.finanse.data

import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeParseException

/**
 * Operacje na danych, przeniesione z modułów aplikacji na komputer (wallets.py,
 * transactions.py, transfers.py, categories.py, tags.py, recurring.py), z tymi samymi
 * regułami walidacji i komunikatami.
 */
class Repository(private val dbProvider: () -> Db) {
    private val db: Db get() = dbProvider()

    // ---------------------------------------------------------------- portfele

    fun wallets(): List<Wallet> = db.query(
        """
        SELECT w.id, w.name, w.currency, w.initial_balance_cents, w.wallet_type,
               w.initial_balance_cents
               + COALESCE((
                   SELECT SUM(CASE t.kind WHEN 'income' THEN p.total_cents
                                          ELSE -p.total_cents END)
                   FROM transactions t
                   JOIN products p ON p.transaction_id = t.id
                   WHERE t.wallet_id = w.id
               ), 0)
               + COALESCE((SELECT SUM(amount_to_cents) FROM transfers WHERE to_wallet_id = w.id), 0)
               - COALESCE((SELECT SUM(amount_from_cents) FROM transfers WHERE from_wallet_id = w.id), 0)
        FROM wallets w
        ORDER BY w.name COLLATE NOCASE
        """,
    ) { Wallet(it.getLong(0), it.getText(1), it.getText(2), it.getLong(3), it.getText(4), it.getLong(5)) }

    private fun walletHasVat(walletId: Long?): Boolean =
        walletId != null && db.one("SELECT wallet_type FROM wallets WHERE id = ?", walletId) { it.getText(0) } == WALLET_VAT

    private fun parseWallet(name: String, currency: String, initialBalance: String): Triple<String, String, Long> {
        val cleanName = name.trim()
        val cleanCurrency = currency.trim().uppercase()
        val errors = mutableListOf<String>()
        if (cleanName.isEmpty() || cleanName.length > MAX_WALLET_NAME) {
            errors.add("Podaj nazwę portfela (do $MAX_WALLET_NAME znaków).")
        }
        if (!Regex("[A-Z]{3}").matches(cleanCurrency)) errors.add("Waluta musi być trzyliterowym kodem, np. PLN.")
        val initial = Money.parseMoneyOrNull(initialBalance.trim().ifEmpty { "0" })
        if (initial == null) errors.add("Niepoprawne saldo początkowe.")
        if (errors.isNotEmpty()) throw ValidationException(errors)
        return Triple(cleanName, cleanCurrency, initial!!)
    }

    fun saveWallet(id: Long?, name: String, currency: String, initialBalance: String, type: String) {
        if (type != WALLET_PLAIN && type != WALLET_VAT) throw ValidationException("Wybierz typ portfela.")
        val (cleanName, cleanCurrency, initial) = parseWallet(name, currency, initialBalance)
        try {
            db.operation {
                if (id == null) {
                    db.exec(
                        "INSERT INTO wallets (name, currency, initial_balance_cents, wallet_type) VALUES (?, ?, ?, ?)",
                        cleanName, cleanCurrency, initial, type,
                    )
                } else {
                    db.exec(
                        "UPDATE wallets SET name = ?, currency = ?, initial_balance_cents = ?, wallet_type = ? WHERE id = ?",
                        cleanName, cleanCurrency, initial, type, id,
                    )
                }
            }
        } catch (error: Exception) {
            if (isUniqueViolation(error)) throw ValidationException("Masz już portfel o tej nazwie.")
            throw error
        }
    }

    fun deleteWallet(id: Long) {
        val hasTransfers = db.one(
            "SELECT 1 FROM transfers WHERE from_wallet_id = ? OR to_wallet_id = ? LIMIT 1", id, id,
        ) { true } != null
        if (hasTransfers) {
            throw ValidationException(
                "Ten portfel ma przelewy. Usuń je najpierw, bo wpływają na saldo drugiego portfela.",
            )
        }
        db.operation { db.exec("DELETE FROM wallets WHERE id = ?", id) }
    }

    fun walletEntryCount(id: Long): Long = db.long("SELECT COUNT(*) FROM transactions WHERE wallet_id = ?", id)

    fun currencies(): List<String> =
        db.query("SELECT DISTINCT currency FROM wallets ORDER BY currency") { it.getText(0) }

    // ---------------------------------------------------------------- kategorie

    fun categories(): List<Category> = db.query(
        """
        SELECT c.id, c.name,
               (SELECT COUNT(*) FROM products p WHERE p.category_id = c.id),
               (SELECT COUNT(*) FROM recurring_products p WHERE p.category_id = c.id)
        FROM categories c
        ORDER BY c.name COLLATE NOCASE
        """,
    ) { Category(it.getLong(0), it.getText(1), it.getLong(2), it.getLong(3)) }
        .sortedBy { polishSortKey(it.name) }

    /** Waluty, w których można ustawić budżet: portfeli i już istniejących budżetów. */
    fun budgetCurrencies(): List<String> =
        db.query("SELECT currency FROM wallets UNION SELECT currency FROM budgets ORDER BY 1") { it.getText(0) }

    /** Miesięczne budżety kategorii: {kategoria: {waluta: grosze}}. */
    fun budgets(): Map<Long, Map<String, Long>> {
        val result = mutableMapOf<Long, MutableMap<String, Long>>()
        db.query("SELECT category_id, currency, amount_cents FROM budgets") {
            result.getOrPut(it.getLong(0)) { mutableMapOf() }[it.getText(1)] = it.getLong(2)
        }
        return result
    }

    /**
     * Nazwa i miesięczne budżety ({waluta: tekst kwoty}, pusty tekst usuwa limit) zapisane
     * razem albo wcale. Błędy nazwy i kwot są zgłaszane jednocześnie, jak update_category.
     */
    fun saveCategory(id: Long?, name: String, budgets: Map<String, String> = emptyMap()) {
        val errors = mutableListOf<String>()
        val clean = name.trim()
        if (clean.isEmpty() || clean.length > MAX_CATEGORY_NAME) {
            errors.add("Podaj nazwę kategorii (do $MAX_CATEGORY_NAME znaków).")
        }
        val parsed = mutableMapOf<String, Long?>()
        for ((currency, raw) in budgets) {
            val text = raw.trim()
            if (text.isEmpty()) {
                parsed[currency] = null
                continue
            }
            val cents = Money.parseMoneyOrNull(text) ?: 0L
            if (cents <= 0) errors.add("Podaj poprawny budżet w $currency albo zostaw pole puste.")
            parsed[currency] = cents
        }
        if (errors.isNotEmpty()) throw ValidationException(errors)
        if (id != null && db.one("SELECT 1 FROM categories WHERE id = ?", id) { true } == null) {
            throw ValidationException("Ta kategoria już nie istnieje.")
        }
        try {
            db.operation {
                val categoryId = if (id == null) {
                    db.insert("INSERT INTO categories (name) VALUES (?)", clean)
                } else {
                    db.exec("UPDATE categories SET name = ? WHERE id = ?", clean, id)
                    id
                }
                for ((currency, cents) in parsed) {
                    if (cents == null) {
                        db.exec("DELETE FROM budgets WHERE category_id = ? AND currency = ?", categoryId, currency)
                    } else {
                        db.exec(
                            """
                            INSERT INTO budgets (category_id, currency, amount_cents) VALUES (?, ?, ?)
                            ON CONFLICT (category_id, currency) DO UPDATE SET amount_cents = excluded.amount_cents
                            """,
                            categoryId, currency, cents,
                        )
                    }
                }
            }
        } catch (error: Exception) {
            if (isUniqueViolation(error)) throw ValidationException("Masz już kategorię o tej nazwie.")
            throw error
        }
    }

    /** Usuwa tylko pustą kategorię, żeby produkty nie traciły jej po cichu. */
    fun deleteCategory(id: Long) {
        val category = categories().firstOrNull { it.id == id } ?: return
        val reason = category.deletionBlockReason
        if (reason.isNotEmpty()) throw ValidationException(reason)
        db.operation { db.exec("DELETE FROM categories WHERE id = ?", id) }
    }

    // ---------------------------------------------------------------- tagi

    /** Nazwy tagów z tekstu po przecinku, bez powtórzeń. */
    fun parseTags(text: String): List<String> {
        val names = mutableListOf<String>()
        val seen = mutableSetOf<String>()
        val errors = mutableListOf<String>()
        for (part in text.split(",")) {
            val name = cleanTag(part)
            if (name.isEmpty() || tagKey(name) in seen) continue
            if (name.length > MAX_TAG_LENGTH) {
                errors.add("Tag „${name.take(20)}…” jest za długi (do $MAX_TAG_LENGTH znaków).")
                continue
            }
            seen.add(tagKey(name))
            names.add(name)
        }
        if (errors.isNotEmpty()) throw ValidationException(errors)
        return names
    }

    fun tagNames(): List<String> =
        db.query("SELECT name FROM tags") { it.getText(0) }.sortedBy { polishSortKey(it) }

    private fun tagsOf(transactionId: Long): List<String> = db.query(
        "SELECT t.name FROM transaction_tags tt JOIN tags t ON t.id = tt.tag_id WHERE tt.transaction_id = ?",
        transactionId,
    ) { it.getText(0) }.sortedBy { polishSortKey(it) }

    /** Zastępuje tagi transakcji; brakujące tagi tworzy. Wywoływać wewnątrz operacji. */
    private fun setTransactionTags(transactionId: Long, names: List<String>) {
        val existing = db.query("SELECT id, name FROM tags") { tagKey(it.getText(1)) to it.getLong(0) }
            .toMap().toMutableMap()
        val tagIds = names.map { name ->
            existing[tagKey(name)] ?: db.insert("INSERT INTO tags (name) VALUES (?)", name)
                .also { existing[tagKey(name)] = it }
        }
        val current = db.query("SELECT tag_id FROM transaction_tags WHERE transaction_id = ?", transactionId) {
            it.getLong(0)
        }.toSet()
        for (tagId in current - tagIds.toSet()) {
            db.exec("DELETE FROM transaction_tags WHERE transaction_id = ? AND tag_id = ?", transactionId, tagId)
        }
        for (tagId in tagIds) {
            if (tagId !in current) {
                db.exec("INSERT INTO transaction_tags (transaction_id, tag_id) VALUES (?, ?)", transactionId, tagId)
            }
        }
    }

    // ---------------------------------------------------------------- lista operacji

    /**
     * Transakcje i przelewy portfeli z okresu, od najnowszych, pogrupowane po dniach.
     * Przelew między wybranymi portfelami pojawia się raz i nie liczy się do sum.
     */
    fun entries(walletIds: Collection<Long>, from: String, to: String, text: String): EntryList {
        if (walletIds.isEmpty()) return EntryList(emptyList(), emptyMap(), emptyMap())
        val marks = walletIds.joinToString(",") { "?" }
        val ids = walletIds.toTypedArray()

        val products = mutableMapOf<Long, MutableList<Product>>()
        db.query(
            """
            SELECT p.transaction_id, p.name, p.category_id, c.name, p.quantity_e5, p.unit_price_e5, p.total_cents
            FROM products p
            JOIN transactions t ON t.id = p.transaction_id
            LEFT JOIN categories c ON c.id = p.category_id
            WHERE t.wallet_id IN ($marks) AND t.occurred_on >= ? AND t.occurred_on <= ?
            ORDER BY p.position
            """,
            *ids, from, to,
        ) {
            products.getOrPut(it.getLong(0)) { mutableListOf() }.add(
                Product(it.getText(1), it.longOrNull(2), it.textOrNull(3), it.getLong(4), it.getLong(5), it.getLong(6)),
            )
        }

        val tags = mutableMapOf<Long, MutableList<String>>()
        db.query(
            """
            SELECT tt.transaction_id, tg.name
            FROM transaction_tags tt
            JOIN tags tg ON tg.id = tt.tag_id
            JOIN transactions t ON t.id = tt.transaction_id
            WHERE t.wallet_id IN ($marks) AND t.occurred_on >= ? AND t.occurred_on <= ?
            """,
            *ids, from, to,
        ) { tags.getOrPut(it.getLong(0)) { mutableListOf() }.add(it.getText(1)) }

        val loanPeople = mutableMapOf<Long, String>()
        db.query(
            """
            SELECT li.transaction_id, l.person
            FROM loan_items li
            JOIN loans l ON l.id = li.loan_id
            JOIN transactions t ON t.id = li.transaction_id
            WHERE t.wallet_id IN ($marks) AND t.occurred_on >= ? AND t.occurred_on <= ?
            """,
            *ids, from, to,
        ) { loanPeople[it.getLong(0)] = it.getText(1) }

        val transactions = db.query(
            """
            SELECT t.id, t.wallet_id, w.name, w.currency, t.kind, t.occurred_on, t.description,
                   t.created_at, COALESCE((SELECT SUM(total_cents) FROM products WHERE transaction_id = t.id), 0),
                   t.to_complete
            FROM transactions t
            JOIN wallets w ON w.id = t.wallet_id
            WHERE t.wallet_id IN ($marks) AND t.occurred_on >= ? AND t.occurred_on <= ?
            """,
            *ids, from, to,
        ) {
            val id = it.getLong(0)
            TransactionEntry(
                id, it.getLong(1), it.getText(2), it.getText(3), it.getText(4), it.getText(5),
                it.getText(6), it.getText(7), it.getLong(8), products[id].orEmpty(),
                tags[id].orEmpty().sortedBy { name -> polishSortKey(name) },
                loanPeople[id], it.getLong(9) != 0L,
            )
        }

        val transfers = db.query(
            """
            SELECT tr.id, tr.from_wallet_id, wf.name, wf.currency, tr.to_wallet_id, wt.name, wt.currency,
                   tr.occurred_on, tr.description, tr.created_at, tr.amount_from_cents, tr.amount_to_cents
            FROM transfers tr
            JOIN wallets wf ON wf.id = tr.from_wallet_id
            JOIN wallets wt ON wt.id = tr.to_wallet_id
            WHERE (tr.from_wallet_id IN ($marks) OR tr.to_wallet_id IN ($marks))
              AND tr.occurred_on >= ? AND tr.occurred_on <= ?
            """,
            *ids, *ids, from, to,
        ) {
            TransferEntry(
                it.getLong(0), it.getLong(1), it.getText(2), it.getText(3), it.getLong(4), it.getText(5),
                it.getText(6), it.getText(7), it.getText(8), it.getText(9), it.getLong(10), it.getLong(11),
            )
        }

        // casefold, bo LIKE w SQLite nie rozpoznaje wielkości polskich liter.
        val needle = text.trim().lowercase()
        val entries = (transactions + transfers)
            .filter { entry ->
                if (needle.isEmpty()) return@filter true
                val names = when (entry) {
                    is TransactionEntry -> listOf(entry.description) + entry.products.map { it.name } + entry.tags
                    is TransferEntry -> listOf(entry.description, entry.fromName, entry.toName)
                }
                names.any { needle in it.lowercase() }
            }
            .sortedWith(compareByDescending<Entry> { it.date }.thenByDescending { it.createdAt }.thenByDescending { it.id })

        val income = mutableMapOf<String, Long>()
        val expense = mutableMapOf<String, Long>()
        val days = entries.groupBy { it.date }.map { (date, dayEntries) ->
            val dayIncome = mutableMapOf<String, Long>()
            val dayExpense = mutableMapOf<String, Long>()
            for (entry in dayEntries.filterIsInstance<TransactionEntry>()) {
                val (dayTotals, totals) = if (entry.kind == INCOME) dayIncome to income else dayExpense to expense
                addTo(dayTotals, entry.currency, entry.totalCents)
                addTo(totals, entry.currency, entry.totalCents)
            }
            Day(date, dayEntries, dayIncome, dayExpense)
        }
        return EntryList(days, income, expense)
    }

    // ---------------------------------------------------------------- płatności z powiadomień

    /**
     * Transakcja do wypełnienia z płatności z powiadomienia. Portfel: zapamiętany dla tej
     * aplikacji, inaczej pierwszy w tej walucie. Kategoria, nazwa produktu i tagi: z reguły
     * importu pasującej do sklepu (jak przy imporcie wyciągu na komputerze), a bez niej
     * z ostatniej transakcji o tym samym opisie.
     */
    fun notificationDraft(
        merchant: String?, fallback: String, cents: Long, currency: String, kind: String,
        date: String, preferredWallet: Long?,
    ): TransactionDraft {
        val wallets = wallets()
        val wallet = wallets.firstOrNull { it.id == preferredWallet && it.currency == currency }
            ?: wallets.firstOrNull { it.currency == currency }
            ?: wallets.firstOrNull()
        val description = (merchant ?: fallback).take(MAX_TEXT_LENGTH)
        val key = io.github.socek.finanse.notifications.PaymentParser.normalize(description)

        data class Rule(val pattern: String, val kind: String?, val categoryId: Long?, val productName: String?, val tags: String)
        val rule = db.query(
            "SELECT pattern, kind, category_id, product_name, tags FROM import_rules ORDER BY position, id",
        ) { Rule(it.getText(0), it.textOrNull(1), it.longOrNull(2), it.textOrNull(3), it.getText(4)) }
            .firstOrNull { (it.kind == null || it.kind == kind) && io.github.socek.finanse.notifications.PaymentParser.normalize(it.pattern) in key }

        var categoryId = rule?.categoryId
        var productName = rule?.productName
        if (rule == null) {
            val previous = db.query(
                """
                SELECT t.description, p.category_id, p.name
                FROM transactions t JOIN products p ON p.transaction_id = t.id
                WHERE t.kind = ?
                ORDER BY t.occurred_on DESC, t.id DESC, p.position
                LIMIT 500
                """,
                kind,
            ) { Triple(it.getText(0), it.longOrNull(1), it.getText(2)) }
                .firstOrNull { io.github.socek.finanse.notifications.PaymentParser.normalize(it.first) == key }
            categoryId = previous?.second
            productName = previous?.third
        }
        return TransactionDraft(
            walletId = wallet?.id,
            kind = kind,
            date = date,
            description = description,
            rows = listOf(
                ProductRow(name = (productName ?: description).take(MAX_TEXT_LENGTH), categoryId = categoryId, price = Money.formatInput(cents)),
            ),
            tags = rule?.tags.orEmpty(),
        )
    }

    /** Transakcje z tą samą kwotą i rodzajem w ciągu dnia od daty, czyli możliwe duplikaty. */
    fun similarTransactions(cents: Long, currency: String, kind: String, date: String): List<String> {
        val day = LocalDate.parse(date)
        return db.query(
            """
            SELECT t.description, t.occurred_on
            FROM transactions t
            JOIN wallets w ON w.id = t.wallet_id
            JOIN products p ON p.transaction_id = t.id
            WHERE w.currency = ? AND t.kind = ? AND t.occurred_on BETWEEN ? AND ?
            GROUP BY t.id
            HAVING SUM(p.total_cents) = ?
            """,
            currency, kind, day.minusDays(1).toString(), day.plusDays(1).toString(), cents,
        ) { "${it.getText(0)} (${it.getText(1)})" }
    }

    // ---------------------------------------------------------------- produkty

    /**
     * Produkty z okresu, od najnowszych, pogrupowane po dniach, jak load_products na
     * komputerze. Tekst szuka w nazwie produktu; `categoryId` = 0 to produkty bez kategorii.
     */
    fun products(walletIds: Collection<Long>, from: String, to: String, text: String, categoryId: Long?): ProductList {
        if (walletIds.isEmpty()) return ProductList(emptyList(), emptyMap(), emptyMap())
        val marks = walletIds.joinToString(",") { "?" }
        val needle = text.trim().lowercase()
        val products = db.query(
            """
            SELECT p.id, p.transaction_id, p.name, p.category_id, c.name, p.quantity_e5,
                   p.unit_price_e5, p.total_cents, p.vat_rate, p.vat_cents,
                   t.kind, t.occurred_on, t.description, w.name, w.currency, w.wallet_type
            FROM products p
            JOIN transactions t ON t.id = p.transaction_id
            JOIN wallets w ON w.id = t.wallet_id
            LEFT JOIN categories c ON c.id = p.category_id
            WHERE t.wallet_id IN ($marks) AND t.occurred_on >= ? AND t.occurred_on <= ?
            ORDER BY t.occurred_on DESC, t.created_at DESC, t.id DESC, p.position
            """,
            *walletIds.toTypedArray(), from, to,
        ) {
            ProductEntry(
                it.getLong(0), it.getLong(1), it.getText(2), it.longOrNull(3), it.textOrNull(4), it.getLong(5),
                it.getLong(6), it.getLong(7), it.intOrNull(8), it.getLong(9), it.getText(10), it.getText(11),
                it.getText(12), it.getText(13), it.getText(14), it.getText(15),
            )
        }.filter { product ->
            (needle.isEmpty() || needle in product.name.lowercase()) &&
                (categoryId == null || (product.categoryId ?: 0L) == categoryId)
        }
        val income = mutableMapOf<String, Long>()
        val expense = mutableMapOf<String, Long>()
        val days = products.groupBy { it.date }.map { (date, list) ->
            val dayIncome = mutableMapOf<String, Long>()
            val dayExpense = mutableMapOf<String, Long>()
            for (product in list) {
                val (day, total) = if (product.kind == INCOME) dayIncome to income else dayExpense to expense
                addTo(day, product.currency, product.totalCents)
                addTo(total, product.currency, product.totalCents)
            }
            ProductDay(date, list, dayIncome, dayExpense)
        }
        return ProductList(days, income, expense)
    }

    /**
     * Zakupy produktu o tej nazwie (bez wielkości liter i nadmiarowych spacji) we wszystkich
     * wydatkach, osobno dla każdej waluty, od najczęstszej. Sklep to opis transakcji.
     */
    fun priceHistory(name: String): List<PriceHistory> {
        val wanted = normalizeName(name)
        val byCurrency = LinkedHashMap<String, MutableList<PricePurchase>>()
        db.query(
            """
            SELECT p.name, p.transaction_id, t.occurred_on, t.description, w.name, w.currency,
                   p.quantity_e5, p.unit_price_e5, p.total_e5
            FROM products p
            JOIN transactions t ON t.id = p.transaction_id
            JOIN wallets w ON w.id = t.wallet_id
            WHERE t.kind = 'expense'
            ORDER BY t.occurred_on, t.created_at, t.id, p.position
            """,
        ) {
            if (normalizeName(it.getText(0)) == wanted) {
                byCurrency.getOrPut(it.getText(5)) { mutableListOf() }.add(
                    PricePurchase(it.getLong(1), it.getText(2), it.getText(3), it.getText(4), it.getLong(6), it.getLong(7), it.getLong(8)),
                )
            }
        }
        return byCurrency.entries
            .sortedWith(compareBy<Map.Entry<String, MutableList<PricePurchase>>> { -it.value.size }.thenBy { it.key })
            .map { (currency, purchases) ->
                val first = purchases.first().unitPriceE5
                val shops = purchases.groupBy { it.shop }.map { (shop, items) ->
                    ShopPrice(shop, items.size, items.minOf { it.unitPriceE5 }, averageE5(items), items.last().unitPriceE5, items.last().date)
                }.sortedWith(compareBy<ShopPrice> { it.averageE5 }.thenBy { it.shop.lowercase() })
                PriceHistory(
                    currency = currency,
                    purchases = purchases,
                    averageE5 = averageE5(purchases),
                    changePercent = if (first != 0L) (purchases.last().unitPriceE5 - first) * 100.0 / first else null,
                    shops = shops,
                )
            }
    }

    // ---------------------------------------------------------------- transakcje

    /** Zwraca (produkty do zapisu, błędy). Puste wiersze pomija. */
    fun parseProductRows(rows: List<ProductRow>, required: Boolean, hasVat: Boolean): Pair<List<ParsedProduct>, List<String>> {
        val categoryIds = db.query("SELECT id FROM categories") { it.getLong(0) }.toSet()
        val products = mutableListOf<ParsedProduct>()
        val errors = mutableListOf<String>()
        var number = 0
        for (row in rows) {
            if (row.isEmpty) continue
            number++
            val name = row.name.trim()
            if (name.isEmpty() || name.length > MAX_TEXT_LENGTH) {
                errors.add("Produkt $number: podaj nazwę (do $MAX_TEXT_LENGTH znaków).")
            }
            if (row.categoryId != null && row.categoryId !in categoryIds) {
                errors.add("Produkt $number: niepoprawna kategoria.")
                continue
            }
            val quantity = try { Money.parseQuantity(row.quantity.trim()) } catch (_: NumberFormatException) {
                errors.add("Produkt $number: niepoprawna ilość.")
                continue
            }
            val price = try { Money.parsePrecise(row.price.trim()) } catch (_: NumberFormatException) { -1L }
            if (price < 0) {
                errors.add("Produkt $number: niepoprawna cena.")
                continue
            }
            // Podana wartość ma pierwszeństwo: cena wyliczona z niej jest zaokrąglona,
            // więc ilość razy cena nie musi dać dokładnie tej samej kwoty.
            var total = Money.lineTotal(quantity, price)
            if (row.total.isNotBlank()) {
                total = try { Money.parsePrecise(row.total.trim()) } catch (_: NumberFormatException) { -1L }
                if (total < 0) {
                    errors.add("Produkt $number: niepoprawna wartość.")
                    continue
                }
            }
            val vatRate = if (hasVat) row.vatRate else null
            if (vatRate != null && vatRate !in VAT_RATES) {
                errors.add("Produkt $number: niepoprawna stawka VAT.")
                continue
            }
            val cents = Money.toCents(total)
            products.add(ParsedProduct(name, row.categoryId, quantity, price, total, cents, vatRate, Money.vatFromGross(cents, vatRate)))
        }
        if (required && number == 0) errors.add("Dodaj co najmniej jeden produkt.")
        if (products.sumOf { it.totalCents } > Money.MAX_TRANSACTION_CENTS) errors.add("Kwota transakcji jest zbyt duża.")
        return products to errors
    }

    private fun validateDate(text: String, errors: MutableList<String>, message: String = "Podaj poprawną datę."): String? =
        try { LocalDate.parse(text.trim()).toString() } catch (_: DateTimeParseException) { errors.add(message); null }

    private data class ValidTransaction(val date: String, val description: String, val products: List<ParsedProduct>, val tags: List<String>)

    private fun validateTransaction(walletId: Long?, draft: TransactionDraft): ValidTransaction {
        val errors = mutableListOf<String>()
        if (walletId == null || db.one("SELECT 1 FROM wallets WHERE id = ?", walletId) { true } == null) {
            errors.add("Wybierz portfel.")
        }
        if (draft.kind != EXPENSE && draft.kind != INCOME) errors.add("Wybierz rodzaj transakcji.")
        val date = validateDate(draft.date, errors)
        val description = draft.description.trim()
        if (description.isEmpty() || description.length > MAX_TEXT_LENGTH) {
            errors.add("Podaj opis (do $MAX_TEXT_LENGTH znaków).")
        }
        val (products, productErrors) = parseProductRows(draft.rows, required = true, hasVat = walletHasVat(walletId))
        errors += productErrors
        val tags = try { parseTags(draft.tags) } catch (error: ValidationException) { errors += error.errors; emptyList() }
        if (errors.isNotEmpty()) throw ValidationException(errors)
        return ValidTransaction(date!!, description, products, tags)
    }

    private fun insertProducts(transactionId: Long, products: List<ParsedProduct>) {
        products.forEachIndexed { position, p ->
            db.exec(
                """
                INSERT INTO products (
                    transaction_id, position, name, category_id,
                    quantity_e5, unit_price_e5, total_e5, total_cents, vat_rate, vat_cents
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                transactionId, position, p.name, p.categoryId, p.quantityE5, p.unitPriceE5,
                p.totalE5, p.totalCents, p.vatRate, p.vatCents,
            )
        }
    }

    private fun insertTransaction(walletId: Long, kind: String, valid: ValidTransaction, toComplete: Boolean = false): Long {
        val id = db.insert(
            "INSERT INTO transactions (wallet_id, kind, occurred_on, description, to_complete) VALUES (?, ?, ?, ?, ?)",
            walletId, kind, valid.date, valid.description, toComplete,
        )
        insertProducts(id, valid.products)
        if (valid.tags.isNotEmpty()) setTransactionTags(id, valid.tags)
        return id
    }

    /** Walidacja i zapis transakcji wewnątrz trwającej operacji, np. pozycji pożyczki. */
    internal fun insertValidatedTransaction(draft: TransactionDraft): Long {
        val valid = validateTransaction(draft.walletId, draft)
        return insertTransaction(draft.walletId!!, draft.kind, valid)
    }

    fun createTransaction(draft: TransactionDraft): Long {
        val valid = validateTransaction(draft.walletId, draft)
        return db.operation { insertTransaction(draft.walletId!!, draft.kind, valid, draft.toComplete) }
    }

    /** Portfel transakcji się nie zmienia, tak jak w aplikacji na komputer. */
    fun updateTransaction(id: Long, draft: TransactionDraft) {
        val walletId = db.one("SELECT wallet_id FROM transactions WHERE id = ?", id) { it.getLong(0) }
            ?: throw ValidationException("Ta transakcja już nie istnieje.")
        val valid = validateTransaction(walletId, draft)
        db.operation {
            db.exec(
                "UPDATE transactions SET kind = ?, occurred_on = ?, description = ?, to_complete = ? WHERE id = ?",
                draft.kind, valid.date, valid.description, draft.toComplete, id,
            )
            db.exec("DELETE FROM products WHERE transaction_id = ?", id)
            insertProducts(id, valid.products)
            setTransactionTags(id, valid.tags)
        }
    }

    /** Usuwa kilka operacji naraz, jako jedną operację w historii zmian. */
    fun deleteEntries(transactionIds: List<Long>, transferIds: List<Long>) {
        db.operation {
            transactionIds.forEach { db.exec("DELETE FROM transactions WHERE id = ?", it) }
            transferIds.forEach { db.exec("DELETE FROM transfers WHERE id = ?", it) }
        }
    }

    fun deleteTransaction(id: Long) {
        db.operation { db.exec("DELETE FROM transactions WHERE id = ?", id) }
    }

    private fun productRows(table: String, column: String, id: Long): List<ProductRow> = db.query(
        """
        SELECT name, category_id, quantity_e5, unit_price_e5, total_e5, vat_rate
        FROM $table WHERE $column = ? ORDER BY position
        """,
        id,
    ) {
        ProductRow(
            name = it.getText(0),
            categoryId = it.longOrNull(1),
            quantity = Money.formatQuantityInput(it.getLong(2)),
            price = Money.formatPreciseInput(it.getLong(3)),
            total = Money.formatPreciseInput(it.getLong(4)),
            vatRate = it.intOrNull(5),
        )
    }

    fun transactionDraft(id: Long): TransactionDraft? {
        val base = db.one("SELECT wallet_id, kind, occurred_on, description, to_complete FROM transactions WHERE id = ?", id) {
            TransactionDraft(it.getLong(0), it.getText(1), it.getText(2), it.getText(3), emptyList(), "", it.getLong(4) != 0L)
        } ?: return null
        return base.copy(rows = productRows("products", "transaction_id", id), tags = tagsOf(id).joinToString(", "))
    }

    /** Nazwy produktów z historii z ostatnią kategorią i ceną, do podpowiedzi. */
    fun productSuggestions(): List<ProductRow> = db.query(
        """
        SELECT p.name, p.category_id, p.unit_price_e5, p.vat_rate
        FROM products p
        JOIN transactions t ON t.id = p.transaction_id
        JOIN (
            SELECT p2.name AS name, MAX(t2.occurred_on || printf('%012d', p2.id)) AS newest
            FROM products p2 JOIN transactions t2 ON t2.id = p2.transaction_id
            GROUP BY p2.name COLLATE NOCASE
        ) latest ON t.occurred_on || printf('%012d', p.id) = latest.newest
        """,
    ) {
        ProductRow(
            name = it.getText(0),
            categoryId = it.longOrNull(1),
            price = Money.formatPreciseInput(it.getLong(2)),
            vatRate = it.intOrNull(3),
        )
    }

    // ---------------------------------------------------------------- przelewy

    private data class ValidTransfer(val date: String, val description: String, val from: Long, val to: Long)

    private fun validateTransfer(draft: TransferDraft): Triple<ValidTransfer, Long, Long> {
        val errors = mutableListOf<String>()
        val byId = wallets().associateBy { it.id }
        val source = draft.fromId?.let { byId[it] }
        val target = draft.toId?.let { byId[it] }
        if (source == null || target == null) errors.add("Wybierz portfel źródłowy i docelowy.")
        else if (source.id == target.id) errors.add("Portfel źródłowy i docelowy muszą być różne.")
        val date = validateDate(draft.date, errors)
        val description = draft.description.trim()
        if (description.length > MAX_TEXT_LENGTH) errors.add("Opis może mieć najwyżej $MAX_TEXT_LENGTH znaków.")
        val centsFrom = Money.parseMoneyOrNull(draft.amountFrom.trim())?.takeIf { it > 0 }
        var centsTo = centsFrom
        if (centsFrom == null) errors.add("Podaj poprawną kwotę przelewu.")
        if (source != null && target != null && source.currency != target.currency) {
            centsTo = Money.parseMoneyOrNull(draft.amountTo.trim())?.takeIf { it > 0 }
            if (centsTo == null) errors.add("Portfele mają różne waluty: podaj kwotę w ${target.currency}.")
        }
        if (errors.isNotEmpty()) throw ValidationException(errors)
        return Triple(ValidTransfer(date!!, description.ifEmpty { "Przelew" }, source!!.id, target!!.id), centsFrom!!, centsTo!!)
    }

    fun saveTransfer(id: Long?, draft: TransferDraft) {
        val (valid, centsFrom, centsTo) = validateTransfer(draft)
        db.operation {
            if (id == null) {
                db.exec(
                    """
                    INSERT INTO transfers (from_wallet_id, to_wallet_id, occurred_on, description,
                                           amount_from_cents, amount_to_cents)
                    VALUES (?, ?, ?, ?, ?, ?)
                    """,
                    valid.from, valid.to, valid.date, valid.description, centsFrom, centsTo,
                )
            } else {
                db.exec(
                    """
                    UPDATE transfers SET from_wallet_id = ?, to_wallet_id = ?, occurred_on = ?, description = ?,
                                         amount_from_cents = ?, amount_to_cents = ?
                    WHERE id = ?
                    """,
                    valid.from, valid.to, valid.date, valid.description, centsFrom, centsTo, id,
                )
            }
        }
    }

    fun transferDraft(id: Long): TransferDraft? = db.one(
        "SELECT from_wallet_id, to_wallet_id, occurred_on, description, amount_from_cents, amount_to_cents FROM transfers WHERE id = ?",
        id,
    ) {
        TransferDraft(
            it.getLong(0), it.getLong(1), it.getText(2), it.getText(3),
            Money.formatInput(it.getLong(4)), Money.formatInput(it.getLong(5)),
        )
    }

    fun deleteTransfer(id: Long) {
        db.operation { db.exec("DELETE FROM transfers WHERE id = ?", id) }
    }

    // ---------------------------------------------------------------- transakcje cykliczne

    fun recurring(): List<Recurring> = db.query(
        """
        SELECT r.id, r.wallet_id, w.name, w.currency, r.kind, r.description, r.remaining,
               r.last_paid_on, r.next_due_on, r.period_unit, r.period_count,
               COUNT(p.id), SUM(p.total_cents),
               (SELECT GROUP_CONCAT(name, ', ') FROM (
                    SELECT DISTINCT c.name
                    FROM recurring_products rp
                    JOIN categories c ON c.id = rp.category_id
                    WHERE rp.recurring_id = r.id
               )),
               r.suspended
        FROM recurring_transactions r
        JOIN wallets w ON w.id = r.wallet_id
        LEFT JOIN recurring_products p ON p.recurring_id = r.id
        GROUP BY r.id
        ORDER BY r.remaining IS NOT NULL AND r.remaining = 0, r.suspended,
                 r.next_due_on IS NULL, r.next_due_on,
                 w.name, r.description, r.id
        """,
    ) {
        Recurring(
            it.getLong(0), it.getLong(1), it.getText(2), it.getText(3), it.getText(4), it.getText(5),
            it.longOrNull(6), it.textOrNull(7), it.textOrNull(8), it.textOrNull(9), it.intOrNull(10),
            it.getLong(11), it.longOrNull(12), it.textOrNull(13), it.getLong(14) != 0L,
        )
    }

    /** Liczba płatności, których termin minął albo przypada dzisiaj. */
    fun countDue(today: LocalDate = LocalDate.now()): Long = db.long(
        """
        SELECT COUNT(*) FROM recurring_transactions
        WHERE next_due_on IS NOT NULL AND next_due_on <= ?
          AND (remaining IS NULL OR remaining > 0)
          AND NOT suspended
        """,
        today.toString(),
    )

    private data class Schedule(val nextDueOn: String?, val unit: String?, val count: Int?, val dueDay: Int?)

    private fun schedule(id: Long): Schedule? = db.one(
        "SELECT next_due_on, period_unit, period_count, due_day FROM recurring_transactions WHERE id = ?", id,
    ) { Schedule(it.textOrNull(0), it.textOrNull(1), it.intOrNull(2), it.intOrNull(3)) }

    private fun advancedDue(schedule: Schedule): String? {
        val due = schedule.nextDueOn ?: return null
        return advanceDue(due, schedule.unit ?: return null, schedule.count ?: 1, schedule.dueDay)
    }

    /** Wartości początkowe zwykłej transakcji, którą użytkownik może jeszcze zmienić. */
    fun paymentDraft(id: Long, today: LocalDate = LocalDate.now()): TransactionDraft? {
        val base = db.one("SELECT wallet_id, kind, description FROM recurring_transactions WHERE id = ?", id) {
            TransactionDraft(it.getLong(0), it.getText(1), today.toString(), it.getText(2), emptyList(), "")
        } ?: return null
        // Bez produktów kwotę i kategorię podaje się dopiero przy płatności.
        val rows = productRows("recurring_products", "recurring_id", id).ifEmpty { listOf(ProductRow(name = base.description)) }
        return base.copy(rows = rows)
    }

    /**
     * Tworzy zwykłą transakcję, zmniejsza licznik i przesuwa termin o jeden okres. Termin
     * liczy się od poprzedniego terminu, więc spóźniona płatność nie przesuwa kolejnych.
     */
    fun payRecurring(id: Long, draft: TransactionDraft): Long {
        val walletId = db.one("SELECT wallet_id FROM recurring_transactions WHERE id = ?", id) { it.getLong(0) }
            ?: throw ValidationException("Ta transakcja cykliczna już nie istnieje.")
        val remaining = db.one("SELECT remaining FROM recurring_transactions WHERE id = ?", id) { it.longOrNull(0) }
        if (remaining == 0L) throw ValidationException("Licznik tej transakcji cyklicznej doszedł już do zera.")
        val valid = validateTransaction(walletId, draft)
        val nextDue = advancedDue(schedule(id)!!)
        return db.operation {
            val transactionId = insertTransaction(walletId, draft.kind, valid, draft.toComplete)
            db.exec(
                """
                UPDATE recurring_transactions
                SET remaining = remaining - 1,
                    last_paid_on = MAX(COALESCE(last_paid_on, ''), ?),
                    next_due_on = ?
                WHERE id = ?
                """,
                valid.date, nextDue, id,
            )
            transactionId
        }
    }

    /** Przesuwa termin o jeden okres bez płatności, np. gdy rachunku w tym miesiącu nie ma. */
    fun skipDue(id: Long) {
        val schedule = schedule(id) ?: throw ValidationException("Ta transakcja cykliczna już nie istnieje.")
        if (schedule.nextDueOn == null) throw ValidationException("Ta transakcja cykliczna nie ma terminu.")
        val suspended = db.long("SELECT suspended FROM recurring_transactions WHERE id = ?", id) != 0L
        if (suspended) throw ValidationException("Ta transakcja cykliczna jest zawieszona.")
        val remaining = db.one("SELECT remaining FROM recurring_transactions WHERE id = ?", id) { it.longOrNull(0) }
        if (remaining == 0L) throw ValidationException("Licznik tej transakcji cyklicznej doszedł już do zera.")
        db.operation {
            db.exec("UPDATE recurring_transactions SET next_due_on = ? WHERE id = ?", advancedDue(schedule), id)
        }
    }

    /** Zawiesza albo wznawia transakcję; termin zostaje taki, jaki był. */
    fun setSuspended(id: Long, suspended: Boolean) {
        db.operation { db.exec("UPDATE recurring_transactions SET suspended = ? WHERE id = ?", suspended, id) }
    }

    // ---------------------------------------------------------------- raport

    /**
     * Przychody i wydatki portfeli jednej waluty z miesiąca, z podziałem na kategorie
     * i budżetami. Transakcje pożyczek się nie liczą.
     */
    fun report(currency: String, month: YearMonth): Report {
        val start = month.atDay(1).toString()
        val end = month.plusMonths(1).atDay(1).toString()
        val budgets = db.query("SELECT category_id, amount_cents FROM budgets WHERE currency = ?", currency) {
            it.getLong(0) to it.getLong(1)
        }.toMap()
        data class Row(val kind: String, val categoryId: Long?, val name: String?, val cents: Long)
        val rows = db.query(
            """
            SELECT t.kind, p.category_id, c.name, SUM(p.total_cents)
            FROM products p
            JOIN transactions t ON t.id = p.transaction_id
            JOIN wallets w ON w.id = t.wallet_id
            LEFT JOIN categories c ON c.id = p.category_id
            WHERE w.currency = ? AND t.occurred_on >= ? AND t.occurred_on < ? AND $NOT_LOAN
            GROUP BY t.kind, p.category_id
            """,
            currency, start, end,
        ) { Row(it.getText(0), it.longOrNull(1), it.textOrNull(2), it.getLong(3)) }

        fun amounts(kind: String, withBudgets: Boolean): List<CategoryAmount> {
            val spent = rows.filter { it.kind == kind && it.cents != 0L }
                .map { CategoryAmount(it.categoryId, it.name ?: NO_CATEGORY_NAME, it.cents, if (withBudgets) it.categoryId?.let { id -> budgets[id] } else null) }
            // Kategoria z budżetem pokazuje się także wtedy, gdy w miesiącu nic na nią nie wydano.
            val unused = if (!withBudgets) emptyList() else {
                val names = categories().associate { it.id to it.name }
                budgets.filterKeys { id -> spent.none { it.categoryId == id } && id in names }
                    .map { (id, cents) -> CategoryAmount(id, names.getValue(id), 0, cents) }
            }
            return (spent + unused).sortedWith(compareByDescending<CategoryAmount> { it.cents }.thenBy { polishSortKey(it.name) })
        }

        val expenses = amounts(EXPENSE, withBudgets = true)
        val incomes = amounts(INCOME, withBudgets = false)
        return Report(currency, incomes.sumOf { it.cents }, expenses.sumOf { it.cents }, expenses, incomes)
    }

    companion object {
        const val MAX_WALLET_NAME = 100
        const val MAX_CATEGORY_NAME = 50
        const val MAX_TEXT_LENGTH = 200
        const val MAX_TAG_LENGTH = 50
        const val NO_CATEGORY_NAME = "Bez kategorii"

        /** Pożyczki, jak przelewy, nie są przychodem ani wydatkiem w raportach. */
        const val NOT_LOAN =
            "t.id NOT IN (SELECT transaction_id FROM loan_items WHERE transaction_id IS NOT NULL)"

        private val WHITESPACE = Regex("\\s+")
        private fun cleanTag(name: String) = name.replace(WHITESPACE, " ").trim()
        private fun tagKey(name: String) = cleanTag(name).lowercase()

        private val POLISH_ORDER = mapOf(
            'ą' to "a~", 'ć' to "c~", 'ę' to "e~", 'ł' to "l~", 'ń' to "n~",
            'ó' to "o~", 'ś' to "s~", 'ź' to "z~", 'ż' to "z~~",
        )

        fun normalizeName(name: String): String = name.replace(WHITESPACE, " ").trim().lowercase()

        /** Średnia cena za jednostkę: suma wartości przez sumę ilości, zaokrąglona. */
        fun averageE5(purchases: List<PricePurchase>): Long {
            val quantity = purchases.sumOf { it.quantityE5 }
            if (quantity == 0L) return 0
            val total = java.math.BigInteger.valueOf(purchases.sumOf { it.totalE5 }) * java.math.BigInteger.valueOf(Money.PRECISE_UNIT)
            return java.math.BigDecimal(total).divide(java.math.BigDecimal(quantity), 0, java.math.RoundingMode.HALF_EVEN).toLong()
        }

        /** Kolejność alfabetyczna z polskimi literami, bez względu na wielkość liter. */
        fun polishSortKey(name: String): String = buildString {
            for (ch in name.lowercase()) append(POLISH_ORDER[ch] ?: ch.toString())
        }

        private fun addTo(totals: MutableMap<String, Long>, currency: String, cents: Long) {
            if (cents != 0L) totals[currency] = (totals[currency] ?: 0L) + cents
        }

        /** Termin o jeden okres później. Miesiące i lata wracają do dnia `dueDay`. */
        fun advanceDue(dueOn: String, unit: String, count: Int, dueDay: Int?): String {
            val due = LocalDate.parse(dueOn)
            return when (unit) {
                "day" -> due.plusDays(count.toLong()).toString()
                "week" -> due.plusWeeks(count.toLong()).toString()
                else -> {
                    val months = count.toLong() * (if (unit == "year") 12 else 1)
                    val target = YearMonth.from(due).plusMonths(months)
                    target.atDay(minOf(dueDay ?: due.dayOfMonth, target.lengthOfMonth())).toString()
                }
            }
        }
    }
}
