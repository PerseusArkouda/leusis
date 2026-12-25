package dev.leusis.app.core

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.ContactsContract
import androidx.core.content.ContextCompat

object ContactsHelper {
    private val phonePunctRegex = Regex("[\\s\\-\\(\\)]+")

    fun searchContacts(ctx: Context, query: String, limit: Int): String {
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            return "ERROR: READ_CONTACTS permission is not granted. Enable Contacts permission for Leusis in Android Settings -> Apps -> Leusis -> Permissions."
        }
        val needle = TextUtils.stripAccents(query)
        val digitNeedle = query.replace(phonePunctRegex, "")
        val matchByDigits = digitNeedle.any { it.isDigit() }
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
                while (cursor.moveToNext() && results.size < limit) {
                    val name = if (nameIdx >= 0) cursor.getString(nameIdx) ?: "" else ""
                    val num = if (numIdx >= 0) cursor.getString(numIdx) ?: "" else ""
                    if (num.isBlank()) continue
                    val normalizedNum = num.replace(phonePunctRegex, "")
                    val matchesName = needle.isEmpty() || TextUtils.stripAccents(name).contains(needle)
                    val matchesDigits = matchByDigits && normalizedNum.contains(digitNeedle)
                    if (!matchesName && !matchesDigits) continue
                    val key = "$name|$normalizedNum"
                    if (seen.add(key)) {
                        results.add("$name: $num")
                    }
                }
            }
            if (results.isEmpty()) {
                "No contacts matched '$query'."
            } else {
                results.joinToString("\n")
            }
        } catch (e: Exception) {
            "ERROR: Contact query failed: ${e.message}"
        }
    }
}
