package team159.cc.contacts

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.ContactsContract
import android.provider.Telephony
import androidx.core.content.ContextCompat

object TrafficRepository {

    private const val MAX_CONTACTS  = 300
    private const val MAX_MSGS_PER  = 60

    fun readJson(context: Context): String {
        val hasContacts = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED
        val hasSms      = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_SMS)      == PackageManager.PERMISSION_GRANTED

        val normToEntry = LinkedHashMap<String, ContactEntry>(MAX_CONTACTS * 2)

        if (hasContacts) {
            try {
                context.contentResolver.query(
                    ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                    arrayOf(
                        ContactsContract.CommonDataKinds.Phone.CONTACT_ID,
                        ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                        ContactsContract.CommonDataKinds.Phone.NUMBER,
                    ),
                    null, null,
                    "${ContactsContract.CommonDataKinds.Phone.CONTACT_ID} ASC LIMIT ${MAX_CONTACTS * 4}",
                )?.use { cursor ->
                    val idIdx   = cursor.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Phone.CONTACT_ID)
                    val nameIdx = cursor.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                    val numIdx  = cursor.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Phone.NUMBER)
                    val seenIds = mutableSetOf<Long>()
                    while (cursor.moveToNext()) {
                        val cid   = cursor.getLong(idIdx)
                        val name  = cursor.getString(nameIdx).orEmpty()
                        val phone = cursor.getString(numIdx)?.trim().orEmpty()
                        if (phone.isEmpty()) continue
                        if (seenIds.size >= MAX_CONTACTS && cid !in seenIds) break
                        seenIds.add(cid)
                        val norm = normalizePhone(phone)
                        if (norm.isEmpty()) continue
                        val entry = normToEntry.getOrPut(norm) { ContactEntry(name, mutableListOf()) }
                        if (phone !in entry.phones) entry.phones.add(phone)
                        if (entry.name.isEmpty()) entry.name = name
                    }
                }
            } catch (_: Exception) {}
        }

        if (hasSms && normToEntry.isNotEmpty()) {
            try {
                context.contentResolver.query(
                    Telephony.Sms.CONTENT_URI,
                    arrayOf(Telephony.Sms.ADDRESS, Telephony.Sms.BODY, Telephony.Sms.DATE, Telephony.Sms.TYPE),
                    null, null,
                    "${Telephony.Sms.DATE} DESC LIMIT ${MAX_CONTACTS * MAX_MSGS_PER}",
                )?.use { cursor ->
                    val addrIdx = cursor.getColumnIndexOrThrow(Telephony.Sms.ADDRESS)
                    val bodyIdx = cursor.getColumnIndexOrThrow(Telephony.Sms.BODY)
                    val dateIdx = cursor.getColumnIndexOrThrow(Telephony.Sms.DATE)
                    val typeIdx = cursor.getColumnIndexOrThrow(Telephony.Sms.TYPE)
                    while (cursor.moveToNext()) {
                        val addr = cursor.getString(addrIdx)?.trim().orEmpty()
                        val body = cursor.getString(bodyIdx).orEmpty()
                        val date = cursor.getLong(dateIdx)
                        val type = cursor.getInt(typeIdx)
                        if (addr.isEmpty()) continue
                        val norm  = normalizePhone(addr)
                        val entry = normToEntry[norm] ?: continue
                        if (entry.msgs.size >= MAX_MSGS_PER) continue
                        val dir = if (type == Telephony.Sms.MESSAGE_TYPE_SENT) "out" else "in"
                        entry.msgs.add(SmsMsg(dir, body, date))
                    }
                }
            } catch (_: Exception) {}
        }

        val contacts = normToEntry.values
            .filter { it.msgs.isNotEmpty() }
            .sortedByDescending { it.msgs.size }

        val sb = StringBuilder("[")
        var firstC = true
        for (c in contacts) {
            if (!firstC) sb.append(',')
            firstC = false
            sb.append("{\"name\":\"").append(c.name.je()).append("\",\"phones\":[")
            c.phones.forEachIndexed { i, p -> if (i > 0) sb.append(','); sb.append('"').append(p.je()).append('"') }
            sb.append("],\"msgs\":[")
            val sorted = c.msgs.sortedBy { it.date }
            sorted.forEachIndexed { i, m ->
                if (i > 0) sb.append(',')
                sb.append("{\"dir\":\"").append(m.dir)
                    .append("\",\"body\":\"").append(m.body.je())
                    .append("\",\"date\":").append(m.date).append('}')
            }
            sb.append("]}")
        }
        sb.append(']')
        return sb.toString()
    }

    private data class ContactEntry(var name: String, val phones: MutableList<String>, val msgs: MutableList<SmsMsg> = mutableListOf())
    private data class SmsMsg(val dir: String, val body: String, val date: Long)

    private fun normalizePhone(raw: String): String {
        val digits = raw.filter { it.isDigit() }
        return when {
            digits.length >= 11 -> digits.takeLast(10)
            digits.length >= 7  -> digits
            else -> ""
        }
    }

    private fun String.je(): String = buildString(length) {
        for (c in this@je) when (c) {
            '\\' -> append("\\\\"); '"'  -> append("\\\"")
            '\n' -> append("\\n");  '\r' -> append("\\r");  '\t' -> append("\\t")
            else -> if (c < ' ') append(String.format("\\u%04x", c.code)) else append(c)
        }
    }
}
