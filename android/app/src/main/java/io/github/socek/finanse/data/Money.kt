package io.github.socek.finanse.data

import java.math.BigInteger

/**
 * Kwoty i ilości na liczbach całkowitych, tak samo jak w finanse/money.py: kwoty sald
 * w groszach, ceny, wartości i ilości produktów w stutysięcznych (`e5`).
 */
object Money {
    const val MAX_AMOUNT_CENTS = 100_000_000_000L // 1 mld w jednostkach waluty
    const val MAX_QUANTITY_E5 = 100_000_000_000L // milion sztuk
    const val PRECISE_PLACES = 5
    const val PRECISE_UNIT = 100_000L
    const val MAX_TRANSACTION_CENTS = 1_000_000_000_000L
    const val NBSP = ' '

    private val WHITESPACE = Regex("\\s")

    private fun parseFixed(text: String, places: Int): BigInteger {
        val cleaned = text.replace(WHITESPACE, "").replace(',', '.')
        val match = Regex("(-?)([0-9]{1,15})(?:\\.([0-9]{1,$places}))?").matchEntire(cleaned)
            ?: throw NumberFormatException(text)
        val (sign, whole, fraction) = match.destructured
        val value = BigInteger(whole) * BigInteger.TEN.pow(places) +
            BigInteger(fraction.padEnd(places, '0'))
        return if (sign.isNotEmpty()) value.negate() else value
    }

    private fun BigInteger.within(limit: Long, text: String): Long {
        if (abs() > BigInteger.valueOf(limit)) throw NumberFormatException(text)
        return toLong()
    }

    fun parseMoney(text: String): Long = parseFixed(text, 2).within(MAX_AMOUNT_CENTS, text)

    /** Kwota w stutysięcznych, np. cena produktu z 5 miejscami po przecinku. */
    fun parsePrecise(text: String): Long =
        parseFixed(text, PRECISE_PLACES).within(MAX_AMOUNT_CENTS * 1000, text)

    /** Ilość w stutysięcznych, zawsze dodatnia. */
    fun parseQuantity(text: String): Long {
        val value = parseFixed(text, PRECISE_PLACES)
        if (value.signum() <= 0 || value > BigInteger.valueOf(MAX_QUANTITY_E5)) {
            throw NumberFormatException(text)
        }
        return value.toLong()
    }

    fun parseMoneyOrNull(text: String): Long? =
        try { parseMoney(text) } catch (_: NumberFormatException) { null }

    /** Wartość pozycji w stutysięcznych, zaokrąglona połowę w górę. */
    fun lineTotal(quantityE5: Long, unitPriceE5: Long): Long {
        val unit = BigInteger.valueOf(PRECISE_UNIT)
        return (BigInteger.valueOf(quantityE5) * BigInteger.valueOf(unitPriceE5) +
            unit / BigInteger.valueOf(2)).divide(unit).toLong()
    }

    /** Grosze, czyli to, co liczy się do sald; połowa grosza idzie w górę. */
    fun toCents(valueE5: Long): Long = Math.floorDiv(valueE5 + 500, 1000L)

    /** Netto z brutto, zaokrąglone połowę w górę. */
    fun netFromGross(gross: Long, rate: Int?): Long {
        if (rate == null || rate == 0) return gross
        return Math.floorDiv(2 * gross * 100 + 100 + rate, 2L * (100 + rate))
    }

    /** VAT w groszach taki, żeby netto i VAT zawsze sumowały się do brutto. */
    fun vatFromGross(grossCents: Long, rate: Int?): Long = grossCents - netFromGross(grossCents, rate)

    private fun grouped(whole: Long): String {
        val digits = whole.toString()
        val out = StringBuilder()
        digits.forEachIndexed { index, ch ->
            if (index > 0 && (digits.length - index) % 3 == 0) out.append(NBSP)
            out.append(ch)
        }
        return out.toString()
    }

    fun format(cents: Long, currency: String = ""): String {
        val sign = if (cents < 0) "-" else ""
        val abs = Math.abs(cents)
        val text = "$sign${grouped(abs / 100)},${(abs % 100).toString().padStart(2, '0')}"
        return if (currency.isNotEmpty()) "$text$NBSP$currency" else text
    }

    /** Kwoty w wielu walutach, np. "10,00 PLN, 5,00 EUR"; walut nigdy nie sumujemy. */
    fun formatTotals(totals: Map<String, Long>, sign: String = ""): String =
        totals.toSortedMap().entries.joinToString(", ") { (currency, cents) ->
            "$sign${format(cents, currency)}"
        }

    /** Kwota do pola formularza, bez separatorów tysięcy. */
    fun formatInput(cents: Long): String {
        val sign = if (cents < 0) "-" else ""
        val abs = Math.abs(cents)
        return "$sign${abs / 100},${(abs % 100).toString().padStart(2, '0')}"
    }

    private fun formatFixed(value: Long, places: Int, minPlaces: Int): String {
        val sign = if (value < 0) "-" else ""
        val unit = BigInteger.TEN.pow(places).toLong()
        val abs = Math.abs(value)
        val digits = (abs % unit).toString().padStart(places, '0').trimEnd('0').padEnd(minPlaces, '0')
        return if (digits.isNotEmpty()) "$sign${abs / unit},$digits" else "$sign${abs / unit}"
    }

    /** Cena lub wartość do pola formularza: co najmniej 2 miejsca, bez utraty dokładności. */
    fun formatPreciseInput(valueE5: Long): String = formatFixed(valueE5, PRECISE_PLACES, 2)

    /** Ilość do pola formularza, bez zbędnych zer. */
    fun formatQuantityInput(quantityE5: Long): String = formatFixed(quantityE5, PRECISE_PLACES, 0)

    /** Ilość na listach, zaokrąglona do 2 miejsc. */
    fun formatQuantity(quantityE5: Long): String = formatFixed(toCents(quantityE5), 2, 0)
}
