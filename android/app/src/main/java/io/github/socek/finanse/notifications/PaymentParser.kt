package io.github.socek.finanse.notifications

import java.text.Normalizer

/** Płatność odczytana z treści powiadomienia banku. */
data class ParsedPayment(
    val cents: Long,
    val currency: String,
    /** "expense" albo "income". */
    val kind: String,
    /** Sklep, odbiorca albo nadawca, jeśli udało się go znaleźć. */
    val merchant: String?,
)

/**
 * Odczytuje kwotę, walutę, rodzaj i sklep z powiadomień o płatnościach (ING, IKO, Revolut
 * i podobnych, po polsku i po angielsku). Bez przykładów z konkretnych banków reguły są
 * ogólne: kwota z walutą przed albo za liczbą, sklep po słowach „w”, „at”, „u”, „od”…
 * Powiadomienia bez kwoty, z prośbą o potwierdzenie albo o odrzuconej płatności pomija.
 */
object PaymentParser {
    private val CURRENCIES = linkedMapOf(
        "zł" to "PLN", "zl" to "PLN", "pln" to "PLN", "eur" to "EUR", "€" to "EUR",
        "usd" to "USD", "$" to "USD", "gbp" to "GBP", "£" to "GBP", "chf" to "CHF",
        "czk" to "CZK", "kč" to "CZK", "huf" to "HUF", "sek" to "SEK", "nok" to "NOK",
        "dkk" to "DKK", "jpy" to "JPY", "¥" to "JPY", "uah" to "UAH",
    )
    private val CURRENCY = CURRENCIES.keys.sortedByDescending { it.length }
        .joinToString("|") { Regex.escape(it) }
    // Tysiące w grupach po 3 cyfry (spacja, kropka lub przecinek), potem 1–2 cyfry po przecinku.
    private const val NUMBER =
        "([-−+]?)\\s?(\\d{1,3}(?:[ \\u00A0\\u202F.,]\\d{3})+(?:[.,]\\d{1,2})?|\\d+(?:[.,]\\d{1,2})?)"

    // Liczba przed walutą („12,50 zł”) albo waluta przed liczbą („€12.50”, „PLN 12,50”).
    private val AMOUNT = Regex(
        "$NUMBER\\s?($CURRENCY)(?![\\p{L}])|(?<![\\p{L}])($CURRENCY)\\s?$NUMBER",
        RegexOption.IGNORE_CASE,
    )

    private val SKIP = listOf(
        "potwierdź", "potwierdz", "zatwierdź", "zatwierdz", "autoryzuj", "confirm", "approve",
        "odrzucon", "nieudan", "niepowodzen", "declined", "failed", "nie powiodł",
    )
    private val BALANCE = listOf("saldo", "dostępn", "dostepn", "balance", "available", "limit")
    private val INCOME = listOf(
        "wpływ", "wplyw", "wpłyn", "wplyn", "otrzyma", "uznani", "zwrot", "przychodząc",
        "przychodzac", "zasilen", "received", "refund", "you got", "money in", "top-up",
        "top up", "topped up", "added to",
    )

    // Po tych słowach zwykle stoi sklep albo osoba.
    private val MERCHANT = Regex(
        "(?:^|\\s)(?:w|we|at|u|do|dla|od|from|to|sklep(?:ie)?:?|odbiorca:?|nadawca:?|" +
            "merchant:?|miejsce:?|płatność w|platnosc w)\\s+(.+)",
        RegexOption.IGNORE_CASE,
    )

    // Na tych słowach kończy się nazwa sklepu.
    private val MERCHANT_END = Regex(
        "(?i)(?:[,;:\\n(]|\\.\\s|\\.$|\\s(?:kart[aąy]|kartą|card|na kwot|kwot[aąy]|dnia|z konta|" +
            "z karty|on|o godz|saldo|balance|zostało|ref)\\b)",
    )

    fun parse(title: String?, text: String?): ParsedPayment? {
        val full = listOfNotNull(title, text).joinToString("\n").trim()
        if (full.isEmpty()) return null
        val lower = full.lowercase()
        if (SKIP.any { it in lower }) return null

        val match = AMOUNT.findAll(full).firstOrNull { candidate ->
            val before = lower.substring(maxOf(0, candidate.range.first - 25), candidate.range.first)
            BALANCE.none { it in before }
        } ?: return null
        val sign = match.groupValues[1].ifEmpty { match.groupValues[5] }
        val number = match.groupValues[2].ifEmpty { match.groupValues[6] }
        val symbol = match.groupValues[3].ifEmpty { match.groupValues[4] }
        val cents = parseNumber(number) ?: return null
        if (cents <= 0) return null
        val currency = CURRENCIES[symbol.lowercase()] ?: return null

        val kind = when {
            sign == "+" -> "income"
            sign == "-" || sign == "−" -> "expense"
            INCOME.any { it in lower } -> "income"
            else -> "expense"
        }
        return ParsedPayment(cents, currency, kind, merchant(full, match.range))
    }

    /** Liczba w groszach; separator dziesiętny to ostatni przecinek lub kropka z 1–2 cyframi po nim. */
    fun parseNumber(text: String): Long? {
        val cleaned = text.replace(Regex("[ \\u00A0\\u202F]"), "")
        val lastSeparator = cleaned.indexOfLast { it == ',' || it == '.' }
        val (whole, fraction) = if (lastSeparator >= 0 && cleaned.length - lastSeparator - 1 in 1..2) {
            cleaned.substring(0, lastSeparator) to cleaned.substring(lastSeparator + 1)
        } else {
            cleaned to ""
        }
        val digits = whole.filter { it.isDigit() }
        if (digits.isEmpty() || digits.length > 12) return null
        return digits.toLong() * 100 + fraction.padEnd(2, '0').toLong()
    }

    private fun merchant(full: String, amount: IntRange): String? {
        // Najpierw tekst za kwotą („12,50 zł w Biedronka”), potem przed nią („Biedronka: 12,50 zł”).
        val after = full.substring(amount.last + 1)
        val candidates = listOf(after, full)
        for (part in candidates) {
            val found = MERCHANT.find(part) ?: continue
            val name = clean(found.groupValues[1])
            if (name != null) return name
        }
        return null
    }

    private fun clean(raw: String): String? {
        val end = MERCHANT_END.find(raw)?.range?.first ?: raw.length
        val name = raw.substring(0, end)
            .replace(AMOUNT, "")
            .replace(Regex("\\s+"), " ")
            .trim(' ', '-', '–', '.', '"', '„', '”', '\'')
        if (name.length < 2 || name.none { it.isLetter() }) return null
        return name.take(60)
    }

    /** Bez wielkości liter i polskich znaków, jak fuzzy.normalize w aplikacji na komputer. */
    fun normalize(text: String): String {
        val lowered = text.lowercase().replace("ł", "l")
        val decomposed = Normalizer.normalize(lowered, Normalizer.Form.NFKD)
        return decomposed.filter { Character.getType(it) != Character.NON_SPACING_MARK.toInt() }
            .split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ")
    }
}
