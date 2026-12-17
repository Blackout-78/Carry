package com.blackout78.carry.core

/** Pure Kotlin rules and file formats. No Android classes here, so it is unit-testable. */

data class Contact(val name: String, val number: String, val more: List<String> = emptyList())

/** The three things every contact must carry together. */
data class Check(val name: Boolean, val number: Boolean, val ringtone: Boolean) {
    val complete: Boolean get() = name && number && ringtone
}

object Rules {
    private const val ALLOWED = "+-(). "

    /** A name counts only if it has at least one letter (a bare number is not a name). */
    fun nameOk(name: String): Boolean = name.any { it.isLetter() }

    /** Valid number: digits plus + - ( ) . space, one optional leading +, 3 to 15 digits. */
    fun numberOk(raw: String): Boolean {
        val s = raw.trim()
        if (s.isEmpty()) return false
        if (!s.all { it.isDigit() || it in ALLOWED }) return false
        if (s.count { it == '+' } > 1 || ('+' in s && s[0] != '+')) return false
        return s.count { it.isDigit() } in 3..15
    }

    fun sameName(a: String, b: String): Boolean = a.trim().equals(b.trim(), ignoreCase = true)

    fun digits(raw: String): String = raw.filter { it.isDigit() }

    fun sameNumber(a: String, b: String): Boolean {
        val x = digits(a)
        val y = digits(b)
        return x.isNotEmpty() && y.isNotEmpty() && x.takeLast(10) == y.takeLast(10)
    }

    /** File-name safe text: last path segment only, no odd characters, keeps the extension. */
    fun safeFileName(raw: String): String {
        val last = raw.substringAfterLast('/').substringAfterLast('\\')
        val cleaned = last
            .map { if (it.isLetterOrDigit() || it == '.' || it == '_' || it == '-' || it == ' ') it else '_' }
            .joinToString("")
            .trim()
            .trim('.')
        if (cleaned.isEmpty()) return "ringtone"
        if (cleaned.length <= 80) return cleaned
        val ext = cleaned.substringAfterLast('.', "").take(8)
        val base = cleaned.substringBeforeLast('.').take(70)
        return if (ext.isEmpty()) base else "$base.$ext"
    }
}

object Vcf {
    fun escape(s: String): String =
        s.replace("\\", "\\\\").replace("\r", "").replace("\n", "\\n").replace(",", "\\,").replace(";", "\\;")

    fun unescape(s: String): String {
        val sb = StringBuilder()
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '\\' && i + 1 < s.length) {
                val n = s[i + 1]
                sb.append(if (n == 'n' || n == 'N') '\n' else n)
                i += 2
            } else {
                sb.append(c)
                i++
            }
        }
        return sb.toString()
    }

    fun write(list: List<Contact>): String = buildString {
        for (c in list) {
            append("BEGIN:VCARD\r\nVERSION:3.0\r\n")
            append("FN:").append(escape(c.name)).append("\r\n")
            append("N:").append(escape(c.name)).append(";;;;\r\n")
            append("TEL;TYPE=CELL:").append(c.number.trim()).append("\r\n")
            for (m in c.more) append("TEL;TYPE=CELL:").append(m.trim()).append("\r\n")
            append("END:VCARD\r\n")
        }
    }

    private fun unfold(text: String): List<String> {
        val out = ArrayList<String>()
        for (line in text.replace("\r\n", "\n").replace('\r', '\n').split('\n')) {
            if ((line.startsWith(" ") || line.startsWith("\t")) && out.isNotEmpty()) {
                out[out.size - 1] = out[out.size - 1] + line.substring(1)
            } else {
                out.add(line)
            }
        }
        return out
    }

    private fun nameFromN(n: String): String {
        val p = n.split(';').map { unescape(it).trim() }
        val given = p.getOrElse(1) { "" }
        val family = p.getOrElse(0) { "" }
        return listOf(given, family).filter { it.isNotBlank() }.joinToString(" ")
    }

    /** Reads vCard text. Name may come back empty; number may come back empty. Never throws. */
    fun read(text: String): List<Contact> {
        val out = ArrayList<Contact>()
        var inCard = false
        var fn = ""
        var n = ""
        var tel = ""
        var more = ArrayList<String>()
        for (line in unfold(text)) {
            val idx = line.indexOf(':')
            if (idx < 0) continue
            val key = line.substring(0, idx).trim().uppercase()
            val value = line.substring(idx + 1)
            val prop = key.substringBefore(';').substringAfterLast('.')
            when {
                key == "BEGIN" && value.trim().equals("VCARD", true) -> {
                    inCard = true; fn = ""; n = ""; tel = ""; more = ArrayList()
                }
                key == "END" && value.trim().equals("VCARD", true) -> {
                    if (inCard) out.add(Contact(fn.ifBlank { nameFromN(n) }, tel, more))
                    inCard = false
                }
                !inCard -> {}
                prop == "FN" -> fn = unescape(value).trim()
                prop == "N" -> n = value
                prop == "TEL" -> {
                    val v = value.trim()
                    if (tel.isEmpty()) tel = v
                    else if (v.isNotEmpty() && !Rules.sameNumber(v, tel) && more.none { Rules.sameNumber(it, v) }) more.add(v)
                }
            }
        }
        return out
    }
}

/** One line per ringtone: card index, number, file name inside the zip. */
data class MapEntry(val index: Int, val number: String, val file: String)

object RingMap {
    const val VCF = "contacts.vcf"
    const val MAP = "ringtones.map"
    const val DIR = "ringtones/"

    fun write(entries: List<MapEntry>): String =
        entries.joinToString("") { "${it.index}\t${it.number.replace('\t', ' ')}\t${it.file.replace('\t', ' ')}\n" }

    fun read(text: String): List<MapEntry> = text.lines().mapNotNull { line ->
        val p = line.split('\t')
        if (p.size < 3) null else p[0].trim().toIntOrNull()?.let { MapEntry(it, p[1], p[2].trim()) }
    }

    /** Match by card position and number; fall back to number alone if the vcf was edited. */
    fun pick(entries: List<MapEntry>, index: Int, number: String): MapEntry? =
        entries.firstOrNull { it.index == index && Rules.sameNumber(it.number, number) }
            ?: entries.firstOrNull { Rules.sameNumber(it.number, number) }
}
