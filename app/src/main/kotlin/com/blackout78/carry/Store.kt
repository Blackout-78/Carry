package com.blackout78.carry

import android.content.ContentProviderOperation
import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.net.Uri
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.ContactsContract.CommonDataKinds.StructuredName
import android.provider.MediaStore
import android.provider.OpenableColumns
import com.blackout78.carry.core.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

class PhoneContact(val id: Long, val name: String, val number: String, val ringtone: String?, val more: List<String> = emptyList())

/** One imported (or skipped) contact, kept so the Verify screen can re-check it later. */
class Row(val id: Long, val name: String, val number: String, val check: Check, val skipped: Boolean, val reason: String)

class Pending(val cards: List<Contact>, val map: List<MapEntry>, val dir: File, val audioCount: Int, val fileName: String)

class ExportReport(val contacts: Int, val ringtones: Int, val error: String?, val unreadable: List<String> = emptyList())

object Store {
    private const val MAX_FILE = 60L * 1024 * 1024
    private const val MAX_TOTAL = 600L * 1024 * 1024

    // ---------- reading the phone ----------

    fun readAll(cr: ContentResolver): List<PhoneContact> {
        val numbers = HashMap<Long, ArrayList<String>>()
        cr.query(Phone.CONTENT_URI, arrayOf(Phone.CONTACT_ID, Phone.NUMBER), null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val list = numbers.getOrPut(c.getLong(0)) { ArrayList() }
                val n = c.getString(1) ?: ""
                if (n.isNotBlank() && list.none { Rules.sameNumber(it, n) }) list.add(n)
            }
        }
        val out = ArrayList<PhoneContact>()
        cr.query(
            ContactsContract.Contacts.CONTENT_URI,
            arrayOf(
                ContactsContract.Contacts._ID,
                ContactsContract.Contacts.DISPLAY_NAME_PRIMARY,
                ContactsContract.Contacts.CUSTOM_RINGTONE
            ),
            null, null, "${ContactsContract.Contacts.DISPLAY_NAME_PRIMARY} COLLATE NOCASE ASC"
        )?.use { c ->
            while (c.moveToNext()) {
                val id = c.getLong(0)
                val ns = numbers[id] ?: emptyList<String>()
                out.add(PhoneContact(id, c.getString(1) ?: "", ns.firstOrNull() ?: "", c.getString(2), ns.drop(1)))
            }
        }
        return out
    }

    fun canOpen(cr: ContentResolver, uri: Uri): Boolean = try {
        cr.openInputStream(uri)?.use { true } ?: false
    } catch (e: Exception) {
        false
    }

    fun check(cr: ContentResolver, pc: PhoneContact): Check = Check(
        Rules.nameOk(pc.name),
        Rules.numberOk(pc.number),
        pc.ringtone != null && canOpen(cr, Uri.parse(pc.ringtone))
    )

    /** Live read-back of one contact: is name, number and ringtone really attached right now? */
    fun verify(cr: ContentResolver, id: Long): Check {
        var name = ""
        var ring: String? = null
        var found = false
        cr.query(
            ContentUris.withAppendedId(ContactsContract.Contacts.CONTENT_URI, id),
            arrayOf(ContactsContract.Contacts.DISPLAY_NAME_PRIMARY, ContactsContract.Contacts.CUSTOM_RINGTONE),
            null, null, null
        )?.use { c ->
            if (c.moveToFirst()) {
                found = true
                name = c.getString(0) ?: ""
                ring = c.getString(1)
            }
        }
        if (!found) return Check(false, false, false)
        var number = ""
        cr.query(
            Phone.CONTENT_URI, arrayOf(Phone.NUMBER), "${Phone.CONTACT_ID}=?", arrayOf(id.toString()), null
        )?.use { c -> if (c.moveToFirst()) number = c.getString(0) ?: "" }
        val r = ring
        return Check(Rules.nameOk(name), Rules.numberOk(number), r != null && canOpen(cr, Uri.parse(r)))
    }

    // ---------- export ----------

    private fun displayName(cr: ContentResolver, uri: Uri): String {
        var name: String? = null
        try {
            cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) name = c.getString(0)
            }
        } catch (e: Exception) {
        }
        var n = Rules.safeFileName(name ?: uri.lastPathSegment ?: "ringtone")
        if (!n.contains('.')) {
            val ext = when (cr.getType(uri)) {
                "audio/mpeg" -> "mp3"
                "audio/mp4", "audio/aac", "audio/x-m4a" -> "m4a"
                "audio/ogg", "application/ogg" -> "ogg"
                "audio/x-wav", "audio/wav" -> "wav"
                "audio/flac" -> "flac"
                else -> "mp3"
            }
            n = "$n.$ext"
        }
        return n
    }

    private fun newDownload(cr: ContentResolver, name: String, mime: String): Uri? {
        val v = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Download")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        return cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v)
    }

    private fun finish(cr: ContentResolver, uri: Uri) {
        cr.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
    }

    /**
     * Builds Contacts.zip. Every contact in [items] must already have a valid number.
     * The zip is written as "pending", re-opened and counted, and only then made visible.
     */
    fun exportZip(cr: ContentResolver, items: List<PhoneContact>, withAudio: Boolean, alsoVcf: Boolean): ExportReport {
        val contacts = items.map { Contact(it.name, it.number, it.more.filter { m -> Rules.numberOk(m) }) }
        val entries = ArrayList<MapEntry>()
        val sources = HashMap<String, Uri>()
        val unreadable = ArrayList<String>()
        items.forEachIndexed { i, pc ->
            val r = pc.ringtone
            if (withAudio && r != null) {
                val u = Uri.parse(r)
                if (canOpen(cr, u)) {
                    val file = "r${i}_" + displayName(cr, u)
                    entries.add(MapEntry(i, pc.number, file))
                    sources[file] = u
                } else {
                    unreadable.add(pc.name)
                }
            }
        }
        val vcf = Vcf.write(contacts)
        val uri = newDownload(cr, "Contacts.zip", "application/zip")
            ?: return ExportReport(0, 0, "Could not create the file in Downloads.")
        try {
            ZipOutputStream(cr.openOutputStream(uri) ?: throw IllegalStateException("no output")).use { z ->
                z.putNextEntry(ZipEntry(RingMap.VCF)); z.write(vcf.toByteArray()); z.closeEntry()
                z.putNextEntry(ZipEntry(RingMap.MAP)); z.write(RingMap.write(entries).toByteArray()); z.closeEntry()
                for (e in entries) {
                    z.putNextEntry(ZipEntry(RingMap.DIR + e.file))
                    (cr.openInputStream(sources.getValue(e.file)) ?: throw IllegalStateException("ringtone unreadable"))
                        .use { it.copyTo(z) }
                    z.closeEntry()
                }
            }
            // re-open and count before keeping it
            var cards = 0
            var audio = 0
            ZipInputStream(cr.openInputStream(uri) ?: throw IllegalStateException("no input")).use { z ->
                var e = z.nextEntry
                while (e != null) {
                    if (e.name == RingMap.VCF) cards = Vcf.read(z.readBytes().toString(Charsets.UTF_8)).size
                    else if (e.name.startsWith(RingMap.DIR)) { z.readBytes(); audio++ }
                    e = z.nextEntry
                }
            }
            if (cards != contacts.size || audio != entries.size) {
                cr.delete(uri, null, null)
                return ExportReport(0, 0, "Check failed: the zip did not match, nothing was saved.")
            }
            finish(cr, uri)
        } catch (e: Exception) {
            try { cr.delete(uri, null, null) } catch (_: Exception) {}
            return ExportReport(0, 0, "Export failed: ${e.message ?: "unknown error"}. Nothing was saved.")
        }
        if (alsoVcf) {
            try {
                newDownload(cr, "Contacts.vcf", "text/x-vcard")?.let { u ->
                    cr.openOutputStream(u)?.use { it.write(vcf.toByteArray()) }
                    finish(cr, u)
                }
            } catch (_: Exception) {
            }
        }
        return ExportReport(contacts.size, entries.size, null, unreadable)
    }

    // ---------- import ----------

    fun fileName(cr: ContentResolver, uri: Uri): String {
        var n = "Contacts.zip"
        try {
            cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) n = c.getString(0) ?: n
            }
        } catch (_: Exception) {
        }
        return n
    }

    private fun copyLimited(input: InputStream, out: OutputStream, budget: LongArray) {
        val buf = ByteArray(16 * 1024)
        var fileTotal = 0L
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            fileTotal += n
            budget[0] += n
            if (fileTotal > MAX_FILE || budget[0] > MAX_TOTAL) throw IllegalStateException("The zip is too large.")
            out.write(buf, 0, n)
        }
    }

    /** Reads the zip: vcf and map into memory, ringtone audio extracted into the cache folder. */
    fun readZip(cr: ContentResolver, uri: Uri, cache: File): Pending {
        val dir = File(cache, "import")
        dir.deleteRecursively()
        dir.mkdirs()
        var vcf: String? = null
        var map = ""
        var audio = 0
        val budget = longArrayOf(0)
        ZipInputStream(cr.openInputStream(uri) ?: throw IllegalStateException("Could not open the file.")).use { z ->
            var e = z.nextEntry
            while (e != null) {
                if (!e.isDirectory) {
                    when {
                        e.name == RingMap.VCF -> vcf = z.readBytes().toString(Charsets.UTF_8)
                        e.name == RingMap.MAP -> map = z.readBytes().toString(Charsets.UTF_8)
                        e.name.startsWith(RingMap.DIR) -> {
                            File(dir, Rules.safeFileName(e.name)).outputStream().use { copyLimited(z, it, budget) }
                            audio++
                        }
                    }
                }
                e = z.nextEntry
            }
        }
        val text = vcf ?: throw IllegalStateException("This is not a Carry zip (no ${RingMap.VCF}).")
        return Pending(Vcf.read(text), RingMap.read(map), dir, audio, fileName(cr, uri))
    }

    private fun mimeFor(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
        "mp3" -> "audio/mpeg"
        "m4a", "aac" -> "audio/mp4"
        "ogg", "oga" -> "audio/ogg"
        "wav" -> "audio/x-wav"
        "flac" -> "audio/flac"
        else -> "audio/mpeg"
    }

    private fun saveRingtone(cr: ContentResolver, file: File): String {
        val v = ContentValues().apply {
            put(MediaStore.Audio.Media.DISPLAY_NAME, file.name)
            put(MediaStore.Audio.Media.MIME_TYPE, mimeFor(file.name))
            put(MediaStore.Audio.Media.RELATIVE_PATH, "Ringtones/Carry")
            put(MediaStore.Audio.Media.IS_RINGTONE, 1)
            put(MediaStore.Audio.Media.IS_PENDING, 1)
        }
        val base = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val uri = cr.insert(base, v) ?: throw IllegalStateException("Could not save the ringtone.")
        try {
            (cr.openOutputStream(uri) ?: throw IllegalStateException("Could not write the ringtone."))
                .use { out -> file.inputStream().use { it.copyTo(out) } }
            cr.update(uri, ContentValues().apply { put(MediaStore.Audio.Media.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) {
            try { cr.delete(uri, null, null) } catch (_: Exception) {}
            throw e
        }
        return uri.toString()
    }

    private fun insertContact(cr: ContentResolver, name: String, number: String, more: List<String>): Long {
        val ops = ArrayList<ContentProviderOperation>()
        ops.add(
            ContentProviderOperation.newInsert(ContactsContract.RawContacts.CONTENT_URI)
                .withValue(ContactsContract.RawContacts.ACCOUNT_TYPE, null)
                .withValue(ContactsContract.RawContacts.ACCOUNT_NAME, null).build()
        )
        ops.add(
            ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                .withValue(ContactsContract.Data.MIMETYPE, StructuredName.CONTENT_ITEM_TYPE)
                .withValue(StructuredName.DISPLAY_NAME, name).build()
        )
        ops.add(
            ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                .withValue(ContactsContract.Data.MIMETYPE, Phone.CONTENT_ITEM_TYPE)
                .withValue(Phone.NUMBER, number)
                .withValue(Phone.TYPE, Phone.TYPE_MOBILE).build()
        )
        for (m in more) {
            ops.add(
                ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                    .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                    .withValue(ContactsContract.Data.MIMETYPE, Phone.CONTENT_ITEM_TYPE)
                    .withValue(Phone.NUMBER, m)
                    .withValue(Phone.TYPE, Phone.TYPE_MOBILE).build()
            )
        }
        val res = cr.applyBatch(ContactsContract.AUTHORITY, ops)
        val rawId = ContentUris.parseId(res[0].uri ?: throw IllegalStateException("Contact not created."))
        var contactId = -1L
        cr.query(
            ContentUris.withAppendedId(ContactsContract.RawContacts.CONTENT_URI, rawId),
            arrayOf(ContactsContract.RawContacts.CONTACT_ID), null, null, null
        )?.use { c -> if (c.moveToFirst()) contactId = c.getLong(0) }
        if (contactId < 0) throw IllegalStateException("Contact not found after saving.")
        return contactId
    }

    private fun setRingtone(cr: ContentResolver, contactId: Long, uri: String?) {
        val v = ContentValues()
        v.put(ContactsContract.Contacts.CUSTOM_RINGTONE, uri)
        cr.update(ContentUris.withAppendedId(ContactsContract.Contacts.CONTENT_URI, contactId), v, null, null)
    }

    /**
     * Order per contact: check the zip data, copy the ringtone, save the contact, link the ringtone,
     * read everything back. A failed contact never stops the batch.
     */
    fun importAll(cr: ContentResolver, p: Pending, onProgress: (Int, Int) -> Unit): List<Row> {
        val rows = ArrayList<Row>()
        val existing = ArrayList(readAll(cr))
        p.cards.forEachIndexed { i, card ->
            onProgress(i, p.cards.size)
            val nameGood = Rules.nameOk(card.name)
            if (!Rules.numberOk(card.number)) {
                rows.add(Row(-1, card.name.ifBlank { "(no name)" }, card.number, Check(nameGood, false, false), true, "No valid number"))
                return@forEachIndexed
            }
            val name = if (nameGood) card.name else card.number
            val more = card.more.filter { Rules.numberOk(it) }
            val dup = existing.firstOrNull { e ->
                Rules.sameName(e.name, name) && (listOf(e.number) + e.more).any { Rules.sameNumber(it, card.number) }
            }
            if (dup != null) {
                rows.add(Row(dup.id, name, card.number, verify(cr, dup.id), false, "Already on this phone, not added again"))
                return@forEachIndexed
            }
            val entry = RingMap.pick(p.map, i, card.number)
            val file = entry?.let { File(p.dir, Rules.safeFileName(it.file)) }?.takeIf { it.isFile }
            var reason = when {
                entry == null -> "No ringtone in the zip for this contact"
                file == null -> "Ringtone file was not in the zip"
                else -> ""
            }
            try {
                val id = insertContact(cr, name, card.number, more)
                if (file != null) {
                    try {
                        setRingtone(cr, id, saveRingtone(cr, file))
                    } catch (e: Exception) {
                        setRingtone(cr, id, null)
                        reason = "Could not save the ringtone"
                    }
                }
                var chk = verify(cr, id)
                if (file != null && !chk.ringtone) {
                    setRingtone(cr, id, null)
                    if (reason.isEmpty()) reason = "Ringtone saved but could not be read back"
                }
                chk = verify(cr, id)
                if (chk.ringtone) reason = ""
                existing.add(PhoneContact(id, name, card.number, null, more))
                rows.add(Row(id, name, card.number, chk, false, reason))
            } catch (e: Exception) {
                rows.add(Row(-1, name, card.number, Check(false, false, false), true, "Could not save: ${e.message ?: "error"}"))
            }
        }
        onProgress(p.cards.size, p.cards.size)
        p.dir.deleteRecursively()
        return rows
    }

    // ---------- keeping the last import for the Verify screen ----------

    fun saveRows(prefs: android.content.SharedPreferences, rows: List<Row>) {
        val a = JSONArray()
        for (r in rows) a.put(
            JSONObject().put("id", r.id).put("name", r.name).put("number", r.number).put("skipped", r.skipped)
                .put("reason", r.reason).put("n", r.check.name).put("t", r.check.number).put("r", r.check.ringtone)
        )
        prefs.edit().putString("rows", a.toString()).apply()
    }

    fun loadRows(prefs: android.content.SharedPreferences): List<Row> {
        val s = prefs.getString("rows", null) ?: return emptyList()
        return try {
            val a = JSONArray(s)
            (0 until a.length()).map {
                val o = a.getJSONObject(it)
                Row(
                    o.getLong("id"), o.getString("name"), o.getString("number"),
                    Check(o.getBoolean("n"), o.getBoolean("t"), o.getBoolean("r")),
                    o.getBoolean("skipped"), o.optString("reason")
                )
            }
        } catch (e: Exception) {
            emptyList()
        }
    }
}
