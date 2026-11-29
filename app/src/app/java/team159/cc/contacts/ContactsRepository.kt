package team159.cc.contacts

import android.Manifest
import android.content.ContentProviderOperation
import android.content.Context
import android.content.pm.PackageManager
import android.provider.ContactsContract
import androidx.core.content.ContextCompat

object ContactsRepository {

    private const val LIMIT = 500
    // Scan at most LIMIT*4 phone rows; after dedup we'll have at most LIMIT contacts.
    private const val ROW_SCAN_LIMIT = LIMIT * 4

    fun readJson(context: Context): String {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS)
            != PackageManager.PERMISSION_GRANTED
        ) return "[]"

        // Query phone records sorted by contact id with a SQL LIMIT so we never scan
        // tens of thousands of rows (common on devices with WhatsApp contacts).
        // Group by CONTACT_ID in-memory to deduplicate phone numbers per contact;
        // grouping by display name would merge same-named people into one record.
        val map = LinkedHashMap<Long, Pair<String, LinkedHashSet<String>>>(LIMIT * 2)
        try {
            context.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                arrayOf(
                    ContactsContract.CommonDataKinds.Phone.CONTACT_ID,
                    ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                    ContactsContract.CommonDataKinds.Phone.NUMBER,
                ),
                null, null,
                "${ContactsContract.CommonDataKinds.Phone.CONTACT_ID} ASC LIMIT $ROW_SCAN_LIMIT",
            )?.use { cursor ->
                val idIdx   = cursor.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Phone.CONTACT_ID)
                val nameIdx = cursor.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                val numIdx  = cursor.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Phone.NUMBER)
                while (cursor.moveToNext()) {
                    val id    = cursor.getLong(idIdx)
                    val name  = cursor.getString(nameIdx).orEmpty()
                    val phone = cursor.getString(numIdx)?.trim().orEmpty()
                    if (phone.isEmpty()) continue
                    // Rows of one contact are contiguous; once we have LIMIT distinct
                    // contacts and hit a new id, all remaining rows are new contacts.
                    if (map.size >= LIMIT && !map.containsKey(id)) break
                    val entry = map[id]
                    if (entry == null) {
                        map[id] = Pair(name, LinkedHashSet<String>().apply { add(phone) })
                    } else {
                        entry.second.add(phone)
                    }
                }
            }
        } catch (_: Exception) {
            return "[]"
        }

        val out = StringBuilder("[")
        var first = true
        for ((_, entry) in map) {
            val (name, phones) = entry
            if (!first) out.append(',')
            first = false
            out.append("{\"name\":\"").append(name.jsonEscape()).append("\",\"phones\":[")
            var firstPhone = true
            for (phone in phones) {
                if (!firstPhone) out.append(',')
                firstPhone = false
                out.append('"').append(phone.jsonEscape()).append('"')
            }
            out.append("]}")
        }
        return out.append(']').toString()
    }

    /**
     * Creates a new contact with [name] and one or more [phones].
     * Returns (true, "") on success or (false, errorMessage) on failure.
     */
    fun write(context: Context, name: String, phones: List<String>): Pair<Boolean, String> {
        val trimmedName = name.trim()
        val trimmedPhones = phones.map { it.trim() }.filter { it.isNotEmpty() }
        if (trimmedName.isEmpty() && trimmedPhones.isEmpty()) return Pair(false, "Нет данных")
        try {
            val ops = ArrayList<ContentProviderOperation>()
            // 1. Raw contact
            ops.add(
                ContentProviderOperation.newInsert(ContactsContract.RawContacts.CONTENT_URI)
                    .withValue(ContactsContract.RawContacts.ACCOUNT_TYPE, null)
                    .withValue(ContactsContract.RawContacts.ACCOUNT_NAME, null)
                    .build()
            )
            // 2. Display name
            if (trimmedName.isNotEmpty()) {
                ops.add(
                    ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                        .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                        .withValue(
                            ContactsContract.Data.MIMETYPE,
                            ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE,
                        )
                        .withValue(
                            ContactsContract.CommonDataKinds.StructuredName.DISPLAY_NAME,
                            trimmedName,
                        )
                        .build()
                )
            }
            // 3. Phone numbers
            for (phone in trimmedPhones) {
                ops.add(
                    ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                        .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                        .withValue(
                            ContactsContract.Data.MIMETYPE,
                            ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE,
                        )
                        .withValue(ContactsContract.CommonDataKinds.Phone.NUMBER, phone)
                        .withValue(
                            ContactsContract.CommonDataKinds.Phone.TYPE,
                            ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE,
                        )
                        .build()
                )
            }
            context.contentResolver.applyBatch(ContactsContract.AUTHORITY, ops)
            return Pair(true, "")
        } catch (e: Exception) {
            return Pair(false, e.message ?: "Ошибка")
        }
    }

    private fun String.jsonEscape(): String = buildString(length) {
        for (c in this@jsonEscape) {
            when (c) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (c < ' ') append(String.format("\\u%04x", c.code)) else append(c)
            }
        }
    }
}
