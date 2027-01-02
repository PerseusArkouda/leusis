package dev.leusis.app.core

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.ContactsContract
import androidx.core.content.ContextCompat

object ContactsHelper {
    const val DEFAULT_LIMIT = 10
    const val MAX_LIMIT = 30

    private val nonDigitRegex = Regex("[^0-9]+")
    private val tokenSplitRegex = Regex("[^\\p{L}\\p{N}]+")
    private const val VOICELESS_GREEK = "θκξπσςτφχψ"

    internal data class PreparedToken(
        val raw: String,
        val elot: String,
        val keyboard: String
    )

    internal data class PreparedContactQuery(
        val trimmed: String,
        val rawQuery: String,
        val digitNeedle: String,
        val tokens: List<PreparedToken>
    ) {
        fun matches(name: String, number: String): Boolean {
            if (trimmed.isEmpty()) return true
            if (digitNeedle.isNotEmpty()) {
                val normalizedNum = stripPhonePunctuation(number)
                if (normalizedNum.contains(digitNeedle)) return true
            }
            val rawName = TextUtils.stripAccents(name)
            if (tokens.isEmpty()) {
                return rawName.contains(rawQuery)
            }
            val elotName = greekToLatin(name)
            val keyboardName = greekToLatinKeyboard(name)
            return tokens.all { t ->
                rawName.contains(t.raw) ||
                    elotName.contains(t.elot) ||
                    keyboardName.contains(t.keyboard) ||
                    elotName.contains(t.keyboard) ||
                    keyboardName.contains(t.elot)
            }
        }
    }

    internal fun clampLimit(limit: Int?): Int = (limit ?: DEFAULT_LIMIT).coerceIn(1, MAX_LIMIT)

    internal fun stripPhonePunctuation(value: String): String =
        value.replace(nonDigitRegex, "")

    internal fun greekToLatin(value: String): String {
        val s = TextUtils.stripAccents(value)
        val out = StringBuilder(s.length + 8)
        var i = 0
        while (i < s.length) {
            val c = s[i]
            val next = if (i + 1 < s.length) s[i + 1] else '\u0000'
            val prevIsLetter = i > 0 && s[i - 1].isLetter()
            if (c == 'ο' && next == 'υ') {
                out.append("ou")
                i += 2
                continue
            }
            if ((c == 'α' || c == 'ε') && next == 'υ') {
                val after = if (i + 2 < s.length) s[i + 2] else '\u0000'
                val isVoiceless = after in VOICELESS_GREEK || !after.isLetter()
                out.append(if (c == 'α') 'a' else 'e')
                out.append(if (isVoiceless) 'f' else 'v')
                i += 2
                continue
            }
            if (c == 'μ' && next == 'π' && !prevIsLetter) {
                out.append('b')
                i += 2
                continue
            }
            if (c == 'ν' && next == 'τ' && !prevIsLetter) {
                out.append('d')
                i += 2
                continue
            }
            if (c == 'γ' && next == 'γ') {
                out.append("ng")
                i += 2
                continue
            }
            if (c == 'γ' && next == 'κ' && !prevIsLetter) {
                out.append('g')
                i += 2
                continue
            }
            if (c == 'γ' && next == 'χ') {
                out.append("nch")
                i += 2
                continue
            }
            if (c == 'γ' && next == 'ξ') {
                out.append("nx")
                i += 2
                continue
            }
            when (c) {
                'α' -> out.append('a')
                'β' -> out.append('v')
                'γ' -> out.append('g')
                'δ' -> out.append('d')
                'ε' -> out.append('e')
                'ζ' -> out.append('z')
                'η' -> out.append('i')
                'θ' -> out.append("th")
                'ι' -> out.append('i')
                'κ' -> out.append('k')
                'λ' -> out.append('l')
                'μ' -> out.append('m')
                'ν' -> out.append('n')
                'ξ' -> out.append('x')
                'ο' -> out.append('o')
                'π' -> out.append('p')
                'ρ' -> out.append('r')
                'σ', 'ς' -> out.append('s')
                'τ' -> out.append('t')
                'υ' -> out.append('y')
                'φ' -> out.append('f')
                'χ' -> out.append("ch")
                'ψ' -> out.append("ps")
                'ω' -> out.append('o')
                else -> out.append(c)
            }
            i++
        }
        return out.toString()
    }

    internal fun greekToLatinKeyboard(value: String): String {
        val s = TextUtils.stripAccents(value)
        val out = StringBuilder(s.length + 8)
        var i = 0
        while (i < s.length) {
            val c = s[i]
            val next = if (i + 1 < s.length) s[i + 1] else '\u0000'
            if (c == 'ο' && next == 'υ') {
                out.append("ou")
                i += 2
                continue
            }
            if ((c == 'ε' || c == 'ο') && next == 'ι') {
                out.append('i')
                i += 2
                continue
            }
            if (c == 'α' && next == 'ι') {
                out.append('e')
                i += 2
                continue
            }
            when (c) {
                'α' -> out.append('a')
                'β' -> out.append('v')
                'γ' -> out.append('g')
                'δ' -> out.append('d')
                'ε' -> out.append('e')
                'ζ' -> out.append('z')
                'η' -> out.append('i')
                'θ' -> out.append("th")
                'ι' -> out.append('i')
                'κ' -> out.append('k')
                'λ' -> out.append('l')
                'μ' -> out.append('m')
                'ν' -> out.append('n')
                'ξ' -> out.append('x')
                'ο' -> out.append('o')
                'π' -> out.append('p')
                'ρ' -> out.append('r')
                'σ', 'ς' -> out.append('s')
                'τ' -> out.append('t')
                'υ' -> out.append('i')
                'φ' -> out.append('f')
                'χ' -> out.append('x')
                'ψ' -> out.append("ps")
                'ω' -> out.append('o')
                else -> out.append(c)
            }
            i++
        }
        return out.toString()
    }

    internal fun prepareQuery(query: String): PreparedContactQuery {
        val trimmed = query.trim()
        val rawQuery = TextUtils.stripAccents(trimmed)
        val digitNeedle = if (trimmed.none { it.isLetter() }) stripPhonePunctuation(trimmed) else ""
        val tokens = rawQuery
            .split(tokenSplitRegex)
            .filter { it.isNotEmpty() }
            .map { token ->
                PreparedToken(
                    raw = token,
                    elot = greekToLatin(token),
                    keyboard = greekToLatinKeyboard(token)
                )
            }
        return PreparedContactQuery(
            trimmed = trimmed,
            rawQuery = rawQuery,
            digitNeedle = digitNeedle,
            tokens = tokens
        )
    }

    internal fun matchesContact(name: String, number: String, query: String): Boolean =
        prepareQuery(query).matches(name, number)

    fun searchContacts(ctx: Context, query: String, limit: Int): String {
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            return "ERROR: READ_CONTACTS permission is not granted. Enable Contacts permission for Leusis in Android Settings -> Apps -> Leusis -> Permissions."
        }
        val prepared = prepareQuery(query)
        val safeLimit = clampLimit(limit)
        val seen = linkedSetOf<String>()
        val results = mutableListOf<String>()
        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER
        )
        return try {
            ctx.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                projection,
                null,
                null,
                "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} ASC"
            )?.use { cursor ->
                val nameIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                val numIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                while (cursor.moveToNext() && results.size < safeLimit) {
                    val name = if (nameIdx >= 0) cursor.getString(nameIdx) ?: "" else ""
                    val num = if (numIdx >= 0) cursor.getString(numIdx) ?: "" else ""
                    if (num.isBlank()) continue
                    if (!prepared.matches(name, num)) continue
                    val normalizedNum = stripPhonePunctuation(num).ifEmpty { num.trim() }
                    val key = "${name.trim()}|$normalizedNum"
                    if (seen.add(key)) {
                        results.add("$name: $num")
                    }
                }
            }
            if (results.isEmpty()) {
                "No contacts matched '${prepared.trimmed}'."
            } else {
                results.joinToString("\n")
            }
        } catch (e: Exception) {
            "ERROR: Contact query failed: ${e.message}"
        }
    }
}
