package io.github.socek.finanse.data

import java.time.LocalDate
import java.time.format.DateTimeParseException

const val LENT = "lent"
const val BORROWED = "borrowed"
const val PRINCIPAL = "principal"
const val REPAYMENT = "repayment"

data class Loan(
    val id: Long,
    val direction: String,
    val person: String,
    val description: String,
    val currency: String,
    val openedOn: String,
    val principalCents: Long,
    val repaidCents: Long,
    val itemCount: Int,
    val lastOn: String,
) {
    val outstandingCents: Long get() = principalCents - repaidCents
    val lent: Boolean get() = direction == LENT
}

/** Pozycja pożyczki: pożyczenie albo spłata, z saldem pożyczki po niej. */
data class LoanItem(
    val id: Long,
    val loanId: Long,
    val transactionId: Long?,
    val role: String,
    val walletName: String?,
    val date: String,
    val description: String,
    val amountCents: Long,
    val balanceCents: Long,
)

data class LinkableTransaction(
    val id: Long,
    val kind: String,
    val date: String,
    val description: String,
    val walletName: String,
    val currency: String,
    val totalCents: Long,
    val role: String,
)

/**
 * Pożyczki udzielone i zaciągnięte, złożone z pozycji: pożyczeń i spłat, jak finanse/loans.py.
 * Pozycja jest poza portfelami albo powiązana z transakcją i wtedy bierze z niej datę, kwotę
 * i rolę: przy pożyczce udzielonej wydatek to pożyczenie, a przychód spłata; przy
 * zaciągniętej odwrotnie.
 */
class Loans(private val dbProvider: () -> Db, private val repository: Repository) {
    private val db: Db get() = dbProvider()

    private data class RawItem(
        val id: Long, val loanId: Long, val transactionId: Long?, val ownRole: String?, val direction: String,
        val kind: String?, val walletName: String?, val date: String, val description: String, val amountCents: Long,
    ) {
        val role: String get() = if (transactionId == null) ownRole ?: PRINCIPAL else roleOf(direction, kind ?: EXPENSE)
    }

    private fun rawItems(where: String, vararg args: Any?): List<RawItem> = db.query(
        """
        SELECT li.id, li.loan_id, li.transaction_id, li.role, l.direction, t.kind, w.name,
               COALESCE(t.occurred_on, li.occurred_on),
               CASE WHEN t.id IS NULL THEN li.description ELSE t.description END,
               CASE WHEN t.id IS NULL THEN li.amount_cents
                    ELSE (SELECT COALESCE(SUM(p.total_cents), 0) FROM products p WHERE p.transaction_id = t.id)
               END
        FROM loan_items li
        JOIN loans l ON l.id = li.loan_id
        LEFT JOIN transactions t ON t.id = li.transaction_id
        LEFT JOIN wallets w ON w.id = t.wallet_id
        $where
        """,
        *args,
    ) {
        RawItem(
            it.getLong(0), it.getLong(1), it.longOrNull(2), it.textOrNull(3), it.getText(4), it.textOrNull(5),
            it.textOrNull(6), it.getText(7), it.textOrNull(8).orEmpty(), it.longOrNull(9) ?: 0L,
        )
    }

    /** Pożyczki z kwotami; najpierw niespłacone, od najnowszych. */
    fun loans(): List<Loan> {
        val items = rawItems("").groupBy { it.loanId }
        return db.query("SELECT id, direction, person, description, currency, opened_on FROM loans") {
            val id = it.getLong(0)
            val own = items[id].orEmpty()
            Loan(
                id, it.getText(1), it.getText(2), it.getText(3), it.getText(4), it.getText(5),
                principalCents = own.filter { item -> item.role == PRINCIPAL }.sumOf { item -> item.amountCents },
                repaidCents = own.filter { item -> item.role == REPAYMENT }.sumOf { item -> item.amountCents },
                itemCount = own.size,
                lastOn = own.maxOfOrNull { item -> item.date } ?: it.getText(5),
            )
        }.sortedWith(
            compareBy<Loan> { it.outstandingCents <= 0 }
                .thenByDescending { it.openedOn }
                .thenByDescending { it.id },
        )
    }

    fun loan(id: Long): Loan? = loans().firstOrNull { it.id == id }

    /** Pozycje pożyczki od najstarszej, z saldem po każdej z nich. */
    fun items(loanId: Long): List<LoanItem> {
        var balance = 0L
        return rawItems("WHERE li.loan_id = ?", loanId)
            .sortedWith(compareBy<RawItem> { it.date }.thenBy { it.id })
            .map { item ->
                balance += if (item.role == PRINCIPAL) item.amountCents else -item.amountCents
                LoanItem(
                    item.id, item.loanId, item.transactionId, item.role, item.walletName, item.date,
                    item.description, item.amountCents, balance,
                )
            }
    }

    private fun item(id: Long): LoanItem? {
        val raw = rawItems("WHERE li.id = ?", id).firstOrNull() ?: return null
        return LoanItem(raw.id, raw.loanId, raw.transactionId, raw.role, raw.walletName, raw.date, raw.description, raw.amountCents, 0)
    }

    private fun amount(text: String): Long? = Money.parseMoneyOrNull(text.trim())?.takeIf { it > 0 }

    private fun date(text: String): String? =
        try { LocalDate.parse(text.trim()).toString() } catch (_: DateTimeParseException) { null }

    private fun validateText(errors: MutableList<String>, person: String, description: String): Pair<String, String> {
        val cleanPerson = person.trim()
        val cleanDescription = description.trim()
        if (cleanPerson.isEmpty() || cleanPerson.length > MAX_TEXT) {
            errors.add("Podaj osobę lub instytucję (do $MAX_TEXT znaków).")
        }
        if (cleanDescription.length > MAX_TEXT) errors.add("Opis może mieć najwyżej $MAX_TEXT znaków.")
        return cleanPerson to cleanDescription
    }

    /** Pozycja poza portfelami albo transakcja w portfelu z pozycją. Wywoływać w operacji. */
    private fun insertItem(
        loanId: Long, direction: String, person: String, role: String, wallet: Wallet?,
        date: String, cents: Long, description: String,
    ): Long {
        if (wallet == null) {
            return db.insert(
                "INSERT INTO loan_items (loan_id, role, occurred_on, amount_cents, description) VALUES (?, ?, ?, ?, ?)",
                loanId, role, date, cents, description,
            )
        }
        val text = description.ifEmpty { defaultDescription(direction, person, role) }
        val draft = TransactionDraft(
            walletId = wallet.id,
            kind = kindOf(direction, role),
            date = date,
            description = text,
            rows = listOf(ProductRow(name = text, price = Money.formatInput(cents))),
            tags = "",
        )
        val transactionId = repository.insertValidatedTransaction(draft)
        return db.insert("INSERT INTO loan_items (loan_id, transaction_id) VALUES (?, ?)", loanId, transactionId)
    }

    /**
     * Nowa pożyczka z pierwszą pozycją, czyli pożyczoną kwotą. Z portfelem pozycja jest
     * transakcją w nim, a bez portfela jest poza portfelami w podanej walucie.
     */
    fun create(
        direction: String, person: String, description: String, openedOn: String, amount: String,
        walletId: Long?, currency: String,
    ): Long {
        val errors = mutableListOf<String>()
        if (direction != LENT && direction != BORROWED) errors.add("Wybierz, czy pożyczkę udzielasz, czy zaciągasz.")
        val (cleanPerson, cleanDescription) = validateText(errors, person, description)
        val opened = date(openedOn)
        if (opened == null) errors.add("Podaj poprawną datę.")
        val cents = amount(amount)
        if (cents == null) errors.add("Podaj poprawną, dodatnią kwotę pożyczki.")
        var wallet: Wallet? = null
        var loanCurrency = currency.trim().uppercase()
        if (walletId != null) {
            wallet = repository.wallets().firstOrNull { it.id == walletId }
            if (wallet == null) errors.add("Wybierz portfel.") else loanCurrency = wallet.currency
        } else if (!Regex("[A-Z]{3}").matches(loanCurrency)) {
            errors.add("Podaj kod waluty z 3 liter, np. PLN.")
        }
        if (errors.isNotEmpty()) throw ValidationException(errors)
        return db.operation {
            val loanId = db.insert(
                "INSERT INTO loans (direction, person, description, currency, opened_on) VALUES (?, ?, ?, ?, ?)",
                direction, cleanPerson, cleanDescription, loanCurrency, opened,
            )
            insertItem(loanId, direction, cleanPerson, PRINCIPAL, wallet, opened!!, cents!!, cleanDescription)
            loanId
        }
    }

    /** Zmienia osobę, opis i datę; rodzaj, waluta i pozycje zostają. */
    fun update(id: Long, person: String, description: String, openedOn: String) {
        val errors = mutableListOf<String>()
        val (cleanPerson, cleanDescription) = validateText(errors, person, description)
        val opened = date(openedOn)
        if (opened == null) errors.add("Podaj poprawną datę.")
        if (errors.isNotEmpty()) throw ValidationException(errors)
        db.operation {
            db.exec(
                "UPDATE loans SET person = ?, description = ?, opened_on = ? WHERE id = ?",
                cleanPerson, cleanDescription, opened, id,
            )
        }
    }

    /** Usuwa pożyczkę i jej pozycje; transakcje zostają w portfelach. */
    fun delete(id: Long) {
        db.operation { db.exec("DELETE FROM loans WHERE id = ?", id) }
    }

    private fun validateItem(
        loan: Loan, role: String, wallet: Wallet?, occurredOn: String, amount: String, description: String,
        freed: Long = 0,
    ): Triple<String, Long, String> {
        val errors = mutableListOf<String>()
        if (role != PRINCIPAL && role != REPAYMENT) errors.add("Wybierz, czy to pożyczenie, czy spłata.")
        if (wallet != null && wallet.currency != loan.currency) {
            errors.add("Wybierz portfel w walucie pożyczki (${loan.currency}).")
        }
        val cents = amount(amount)
        val left = loan.outstandingCents + freed
        if (cents == null) {
            errors.add("Podaj poprawną, dodatnią kwotę.")
        } else if (role == REPAYMENT && cents > left) {
            errors.add(
                "Kwota spłaty jest większa niż pozostało do spłacenia (${Money.formatInput(maxOf(left, 0))} ${loan.currency}).",
            )
        }
        val day = date(occurredOn)
        if (day == null) errors.add("Podaj poprawną datę.")
        val text = description.trim()
        if (text.length > MAX_TEXT) errors.add("Opis może mieć najwyżej $MAX_TEXT znaków.")
        if (errors.isNotEmpty()) throw ValidationException(errors)
        return Triple(day!!, cents!!, text)
    }

    /** Nowe pożyczenie lub spłata; z portfelem jako transakcja w nim. */
    fun addItem(loanId: Long, role: String, occurredOn: String, amount: String, description: String, walletId: Long?): Long {
        val loan = loan(loanId) ?: throw ValidationException("Pożyczka nie istnieje.")
        val wallet = walletId?.let { id -> repository.wallets().firstOrNull { it.id == id } }
        if (walletId != null && wallet == null) throw ValidationException("Wybierz portfel.")
        val (day, cents, text) = validateItem(loan, role, wallet, occurredOn, amount, description)
        return db.operation { insertItem(loan.id, loan.direction, loan.person, role, wallet, day, cents, text) }
    }

    /** Zmienia pozycję poza portfelami; pozycję z transakcją zmienia się w transakcji. */
    fun updateItem(itemId: Long, role: String, occurredOn: String, amount: String, description: String) {
        val item = item(itemId) ?: throw ValidationException("Pozycja nie istnieje.")
        if (item.transactionId != null) throw ValidationException("Tę pozycję tworzy transakcja: zmień samą transakcję.")
        val loan = loan(item.loanId) ?: throw ValidationException("Pożyczka nie istnieje.")
        // Bez edytowanej pozycji zostaje więcej (gdy była spłatą) albo mniej (pożyczeniem).
        val freed = if (item.role == REPAYMENT) item.amountCents else -item.amountCents
        val (day, cents, text) = validateItem(loan, role, null, occurredOn, amount, description, freed)
        db.operation {
            db.exec(
                "UPDATE loan_items SET role = ?, occurred_on = ?, amount_cents = ?, description = ? WHERE id = ?",
                role, day, cents, text, itemId,
            )
        }
    }

    /** Usuwa pozycję; powiązana transakcja zostaje w portfelu. */
    fun deleteItem(itemId: Long) {
        db.operation { db.exec("DELETE FROM loan_items WHERE id = ?", itemId) }
    }

    fun itemDraft(itemId: Long): LoanItem? = item(itemId)

    fun loanOfTransaction(transactionId: Long): Loan? {
        val loanId = db.one("SELECT loan_id FROM loan_items WHERE transaction_id = ?", transactionId) { it.getLong(0) }
            ?: return null
        return loan(loanId)
    }

    /** Osoba pożyczki dla każdej powiązanej transakcji. */
    fun peopleByTransaction(): Map<Long, String> = db.query(
        "SELECT li.transaction_id, l.person FROM loan_items li JOIN loans l ON l.id = li.loan_id WHERE li.transaction_id IS NOT NULL",
    ) { it.getLong(0) to it.getText(1) }.toMap()

    /** Transakcje w walucie pożyczki, niepowiązane z żadną pożyczką, od najnowszych. */
    fun linkableTransactions(loanId: Long, limit: Int = 200): List<LinkableTransaction> {
        val loan = loan(loanId) ?: return emptyList()
        return db.query(
            """
            SELECT t.id, t.kind, t.occurred_on, t.description, w.name, w.currency,
                   COALESCE(SUM(p.total_cents), 0)
            FROM transactions t
            JOIN wallets w ON w.id = t.wallet_id
            LEFT JOIN products p ON p.transaction_id = t.id
            WHERE w.currency = ? AND ${Repository.NOT_LOAN}
            GROUP BY t.id
            ORDER BY t.occurred_on DESC, t.id DESC
            LIMIT ?
            """,
            loan.currency, limit,
        ) {
            LinkableTransaction(
                it.getLong(0), it.getText(1), it.getText(2), it.getText(3), it.getText(4), it.getText(5), it.getLong(6),
                roleOf(loan.direction, it.getText(1)),
            )
        }
    }

    /** Dodaje istniejącą transakcję jako pozycję; transakcja należy do jednej pożyczki. */
    fun link(loanId: Long, transactionId: Long) {
        val loan = loan(loanId)
        val currency = db.one(
            "SELECT w.currency FROM transactions t JOIN wallets w ON w.id = t.wallet_id WHERE t.id = ?", transactionId,
        ) { it.getText(0) }
        if (loan == null || currency == null) throw ValidationException("Wybierz pożyczkę i transakcję.")
        if (currency != loan.currency) {
            throw ValidationException("Transakcja jest w $currency, a pożyczka w ${loan.currency}.")
        }
        val current = loanOfTransaction(transactionId)
        if (current != null && current.id != loanId) {
            throw ValidationException("Transakcja jest już powiązana z pożyczką „${current.person}”. Najpierw ją odłącz.")
        }
        if (current != null) return
        db.operation { db.exec("INSERT INTO loan_items (loan_id, transaction_id) VALUES (?, ?)", loanId, transactionId) }
    }

    /** Osoba nowej pożyczki bez zbędnych spacji; błąd, gdy jest pusta albo za długa. */
    fun validatePerson(person: String): String {
        val errors = mutableListOf<String>()
        val (clean, _) = validateText(errors, person, "")
        if (errors.isNotEmpty()) throw ValidationException(errors)
        return clean
    }

    /**
     * Ustawia pożyczkę transakcji: istniejącą (`loanId`), nową dla `newPerson` albo żadną.
     * Nowa pożyczka ma rodzaj wynikający z transakcji (wydatek to udzielona, przychód
     * zaciągnięta), jej walutę i datę, a transakcja jest jej pierwszą pozycją.
     */
    fun setTransactionLoan(transactionId: Long, loanId: Long?, newPerson: String?): Long? {
        val summary = db.one(
            "SELECT t.kind, w.currency, t.occurred_on FROM transactions t JOIN wallets w ON w.id = t.wallet_id WHERE t.id = ?",
            transactionId,
        ) { Triple(it.getText(0), it.getText(1), it.getText(2)) } ?: throw ValidationException("Transakcja nie istnieje.")
        val (kind, currency, date) = summary
        val person = newPerson?.let { validatePerson(it) }
        val loan = if (person == null && loanId != null) {
            loan(loanId) ?: throw ValidationException("Wybierz pożyczkę.")
        } else null
        if (loan != null && loan.currency != currency) {
            throw ValidationException("Transakcja jest w $currency, a pożyczka w ${loan.currency}.")
        }
        if (loan != null && loanOfTransaction(transactionId)?.id == loan.id) return loan.id
        return db.operation {
            db.exec("DELETE FROM loan_items WHERE transaction_id = ?", transactionId)
            var target = loan?.id
            if (person != null) {
                target = db.insert(
                    "INSERT INTO loans (direction, person, description, currency, opened_on) VALUES (?, ?, '', ?, ?)",
                    if (kind == EXPENSE) LENT else BORROWED, person, currency, date,
                )
            }
            if (target != null) {
                db.insert("INSERT INTO loan_items (loan_id, transaction_id) VALUES (?, ?)", target, transactionId)
            }
            target
        }
    }

    /** Usuwa pozycję transakcji z pożyczki; transakcja zostaje w portfelu. */
    fun unlink(transactionId: Long) {
        db.operation { db.exec("DELETE FROM loan_items WHERE transaction_id = ?", transactionId) }
    }

    companion object {
        const val MAX_TEXT = 200

        /** Rodzaj transakcji, który zwiększa pożyczkę. */
        fun principalKind(direction: String) = if (direction == LENT) EXPENSE else INCOME

        /** Rodzaj transakcji, który spłaca pożyczkę. */
        fun repaymentKind(direction: String) = if (direction == LENT) INCOME else EXPENSE

        fun roleOf(direction: String, kind: String) = if (kind == principalKind(direction)) PRINCIPAL else REPAYMENT

        fun kindOf(direction: String, role: String) = if (role == PRINCIPAL) principalKind(direction) else repaymentKind(direction)

        fun defaultDescription(direction: String, person: String, role: String): String = when {
            role == REPAYMENT -> "Spłata pożyczki – $person"
            direction == LENT -> "Pożyczka dla $person"
            else -> "Pożyczka od $person"
        }

        fun directionName(direction: String) = if (direction == LENT) "Udzielona" else "Zaciągnięta"

        fun roleName(role: String) = if (role == PRINCIPAL) "Pożyczenie" else "Spłata"
    }
}
