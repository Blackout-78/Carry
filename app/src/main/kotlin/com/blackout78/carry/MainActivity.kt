package com.blackout78.carry

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import com.blackout78.carry.core.*
import kotlin.concurrent.thread

private val C_BG = Color.parseColor("#0A0E1A")
private val C_S1 = Color.parseColor("#131A2E")
private val C_S2 = Color.parseColor("#1B2440")
private val C_LINE = Color.parseColor("#2A3350")
private val C_TXT = Color.parseColor("#E8ECF5")
private val C_MUT = Color.parseColor("#A3AFCB")
private val C_ACC = Color.parseColor("#7AA2FF")
private val C_OK = Color.parseColor("#6FD6A0")
private val C_OKBG = Color.parseColor("#16352A")
private val C_BAD = Color.parseColor("#FF8A80")
private val C_BADBG = Color.parseColor("#3A2024")

private const val REQ_PERM = 1
private const val REQ_PICK = 2
private const val RELEASES = "https://github.com/Blackout-78/Carry/releases"

class MainActivity : Activity() {
    private lateinit var content: FrameLayout
    private lateinit var nav: LinearLayout
    private lateinit var prefs: SharedPreferences
    private var tab = 0

    // Export state
    private var phone: List<PhoneContact> = emptyList()
    private val checks = HashMap<Long, Check>()
    private val selected = HashSet<Long>()
    private var query = ""
    private var loaded = false
    private var exportMsg = ""
    private var busy = false
    private var exportList: LinearLayout? = null
    private var summary: TextView? = null

    // Import state
    private var pending: Pending? = null
    private var importMsg = ""
    private var progressNow = 0
    private var progressMax = 0

    // Verify state
    private var rows: List<Row> = emptyList()
    private var filter = 0

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = getSharedPreferences("carry", MODE_PRIVATE)
        window.statusBarColor = C_S1
        window.navigationBarColor = C_S1
        rows = Store.loadRows(prefs)

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(C_BG) }
        content = FrameLayout(this)
        root.addView(content, LinearLayout.LayoutParams(-1, 0, 1f))
        val stampRow = LinearLayout(this).apply { setPadding(dp(12), dp(4), dp(12), dp(8)) }
        stampRow.addView(tv(stamp(), 11f, C_MUT).apply {
            background = shape(C_S1, 6)
            setPadding(dp(8), dp(3), dp(8), dp(3))
        })
        root.addView(stampRow, LinearLayout.LayoutParams(-1, -2))
        nav = LinearLayout(this).apply { setBackgroundColor(C_S1) }
        root.addView(nav, LinearLayout.LayoutParams(-1, dp(70)))
        setContentView(root)
        show()
        if (hasPerms()) loadContacts()
    }

    // ---------- small helpers ----------

    private fun version(): String = try {
        val i = packageManager.getPackageInfo(packageName, 0)
        "${i.versionName} (build ${i.longVersionCode})"
    } catch (e: Exception) {
        "?"
    }

    private fun stamp() = try {
        val i = packageManager.getPackageInfo(packageName, 0)
        "v${i.versionName} · build ${i.longVersionCode}"
    } catch (e: Exception) {
        "v?"
    }

    private fun shape(color: Int, radius: Int, stroke: Int = 0, strokeColor: Int = 0) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
        if (stroke > 0) setStroke(dp(stroke), strokeColor)
    }

    private fun tv(text: String, size: Float = 14f, color: Int = C_TXT, bold: Boolean = false) = TextView(this).apply {
        this.text = text
        textSize = size
        setTextColor(color)
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    private fun gap(h: Int) = View(this).apply { layoutParams = LinearLayout.LayoutParams(-1, dp(h)) }

    private fun button(text: String, filled: Boolean, enabled: Boolean = true, onClick: () -> Unit) = Button(this).apply {
        this.text = text
        isAllCaps = false
        textSize = 16f
        typeface = Typeface.DEFAULT_BOLD
        stateListAnimator = null
        isEnabled = enabled
        if (filled) {
            background = shape(if (enabled) C_ACC else C_S2, 26)
            setTextColor(if (enabled) C_BG else C_MUT)
        } else {
            background = shape(C_S2, 26, 1, C_ACC)
            setTextColor(C_ACC)
        }
        setOnClickListener { onClick() }
    }

    private fun pad16(v: View, top: Int = 0, bottom: Int = 0): View {
        v.layoutParams = LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(16), dp(top), dp(16), dp(bottom)) }
        return v
    }

    private fun topBar(title: String) = LinearLayout(this).apply {
        setBackgroundColor(C_S1)
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(16), 0, dp(16), 0)
        addView(tv(title, 20f, C_TXT, true))
        layoutParams = LinearLayout.LayoutParams(-1, dp(56))
    }

    private fun screen(title: String): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(topBar(title))
    }

    private fun scroll(inner: View): ScrollView = ScrollView(this).apply {
        addView(inner)
        layoutParams = LinearLayout.LayoutParams(-1, 0, 1f)
    }

    private fun vbox() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

    private fun pill(label: String, ok: Boolean) = tv("${if (ok) "✓" else "✕"} $label", 11f, if (ok) C_OK else C_BAD, true).apply {
        background = shape(if (ok) C_OKBG else C_BADBG, 11)
        setPadding(dp(8), dp(3), dp(8), dp(3))
        contentDescription = "$label ${if (ok) "attached" else "missing"}"
    }

    // ---------- permissions ----------

    private fun needed(): Array<String> {
        val list = arrayListOf(Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS)
        if (Build.VERSION.SDK_INT >= 33) list.add(Manifest.permission.READ_MEDIA_AUDIO)
        else list.add(Manifest.permission.READ_EXTERNAL_STORAGE)
        return list.toTypedArray()
    }

    private fun hasPerms() = needed().all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    private fun askPerms() = requestPermissions(needed(), REQ_PERM)

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, perms, results)
        if (hasPerms()) loadContacts() else show()
    }

    private fun loadContacts() {
        thread {
            val all = Store.readAll(contentResolver)
            val c = HashMap<Long, Check>()
            for (p in all) c[p.id] = Store.check(contentResolver, p)
            runOnUiThread {
                phone = all
                checks.clear(); checks.putAll(c)
                selected.clear()
                selected.addAll(all.filter { c[it.id]?.complete == true }.map { it.id })
                loaded = true
                show()
            }
        }
    }

    // ---------- navigation ----------

    private fun show() {
        content.removeAllViews()
        content.addView(
            when (tab) {
                0 -> exportScreen()
                1 -> importScreen()
                2 -> verifyScreen()
                else -> settingsScreen()
            },
            FrameLayout.LayoutParams(-1, -1)
        )
        buildNav()
    }

    private fun buildNav() {
        nav.removeAllViews()
        val names = listOf("Export", "Import", "Verify", "Settings")
        val icons = listOf(R.drawable.ic_export, R.drawable.ic_import, R.drawable.ic_verify, R.drawable.ic_settings)
        for (i in names.indices) {
            val on = i == tab
            val col = if (on) C_ACC else C_MUT
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                contentDescription = names[i]
                setOnClickListener { tab = i; show() }
            }
            val iconBox = FrameLayout(this).apply { if (on) background = shape(C_S2, 14) }
            iconBox.addView(
                ImageView(this).apply { setImageResource(icons[i]); setColorFilter(col) },
                FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER)
            )
            item.addView(iconBox, LinearLayout.LayoutParams(dp(52), dp(28)))
            item.addView(tv(names[i], 11f, col, on).apply { gravity = Gravity.CENTER })
            nav.addView(item, LinearLayout.LayoutParams(0, -1, 1f))
        }
    }

    // ---------- 1. Export ----------

    private fun needsPerms(): View? {
        if (hasPerms()) return null
        val box = vbox().apply { setPadding(dp(16), dp(24), dp(16), 0) }
        box.addView(tv("Carry needs access to your contacts and your audio files to read ringtones and save them.", 14f, C_MUT))
        box.addView(gap(16))
        box.addView(button("Allow access", true) { askPerms() }, LinearLayout.LayoutParams(-1, dp(52)))
        return box
    }

    private fun exportScreen(): View {
        val s = screen("Export")
        needsPerms()?.let { s.addView(it); return s }
        if (!loaded) {
            s.addView(tv("Reading contacts…", 14f, C_MUT).apply { setPadding(dp(16), dp(24), dp(16), 0) })
            return s
        }
        val search = EditText(this).apply {
            hint = "Search contacts"
            setHintTextColor(C_MUT)
            setTextColor(C_TXT)
            textSize = 14f
            setSingleLine()
            background = shape(C_S1, 20)
            setPadding(dp(16), 0, dp(16), 0)
            setText(query)
            addTextChangedListener(object : TextWatcher {
                override fun afterTextChanged(e: Editable?) { query = e?.toString() ?: ""; refreshList() }
                override fun beforeTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
                override fun onTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
            })
        }
        s.addView(search, LinearLayout.LayoutParams(-1, dp(40)).apply { setMargins(dp(16), dp(12), dp(16), dp(8)) })
        val list = vbox()
        exportList = list
        s.addView(scroll(list))
        val sum = tv("", 13f, C_MUT)
        summary = sum
        s.addView(pad16(sum, 8, 4))
        val canExport = !busy && selected.isNotEmpty()
        s.addView(
            button(if (busy) "Exporting…" else "Export to ZIP", true, canExport) { runExport() },
            LinearLayout.LayoutParams(-1, dp(52)).apply { setMargins(dp(16), dp(4), dp(16), dp(4)) }
        )
        s.addView(pad16(tv(if (exportMsg.isEmpty()) "Saves Contacts.zip to Downloads. Nothing leaves this phone." else exportMsg, 12f, C_MUT), 4, 8))
        refreshList()
        return s
    }

    private fun refreshList() {
        val list = exportList ?: return
        list.removeAllViews()
        val q = query.trim().lowercase()
        val shown = phone.filter { q.isEmpty() || it.name.lowercase().contains(q) || it.number.contains(q) }
        for (p in shown) list.addView(contactRow(p))
        val missing = phone.count { checks[it.id]?.let { c -> c.number && !c.ringtone } == true }
        summary?.text = "${selected.size} of ${phone.size} selected" +
            (if (missing > 0) "   ·   $missing without ringtone" else "")
    }

    private fun contactRow(p: PhoneContact): View {
        val c = checks[p.id] ?: Check(false, false, false)
        val row = LinearLayout(this).apply {
            setPadding(dp(16), dp(10), dp(16), dp(10))
            gravity = Gravity.CENTER_VERTICAL
        }
        val initial = (p.name.firstOrNull { it.isLetterOrDigit() } ?: '?').uppercaseChar().toString()
        row.addView(tv(initial, 16f, C_ACC, true).apply { gravity = Gravity.CENTER; background = shape(C_S2, 18) }, LinearLayout.LayoutParams(dp(36), dp(36)))
        val col = vbox().apply { setPadding(dp(12), 0, dp(8), 0) }
        col.addView(tv(p.name.ifBlank { "(no name)" }, 16f, C_TXT, true))
        col.addView(tv(p.number.ifBlank { "no number" } + (if (p.more.isNotEmpty()) "  +${p.more.size} more" else ""), 13f, C_MUT))
        val chipText: String
        val bad: Boolean
        when {
            !c.number -> { chipText = "No valid number: skipped"; bad = true }
            !c.ringtone -> { chipText = "No custom ringtone"; bad = true }
            else -> { chipText = "♪ Custom ringtone"; bad = false }
        }
        col.addView(tv(chipText, 11f, if (bad) C_BAD else C_TXT).apply {
            background = shape(if (bad) C_BADBG else C_S2, 10)
            setPadding(dp(8), dp(2), dp(8), dp(2))
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(2) }
        })
        row.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(CheckBox(this).apply {
            buttonTintList = ColorStateList.valueOf(C_ACC)
            contentDescription = "Select ${p.name}"
            isEnabled = c.number
            isChecked = p.id in selected
            setOnCheckedChangeListener { _, on ->
                if (on) selected.add(p.id) else selected.remove(p.id)
                refreshList()
            }
        })
        return row
    }

    private fun runExport() {
        if (busy) return
        val chosen = phone.filter { it.id in selected && checks[it.id]?.number == true }
        if (chosen.isEmpty()) return
        busy = true
        exportMsg = ""
        show()
        thread {
            val rep = Store.exportZip(contentResolver, chosen, prefs.getBoolean("audio", true), prefs.getBoolean("vcf", true))
            runOnUiThread {
                busy = false
                exportMsg = rep.error ?: ("Saved Contacts.zip to Downloads: ${rep.contacts} contacts, ${rep.ringtones} ringtones." +
                    (if (rep.unreadable.isNotEmpty()) " Ringtone not readable (private to another app, or deleted), saved without it: ${rep.unreadable.joinToString(", ")}." else ""))
                show()
            }
        }
    }

    // ---------- 2. Import ----------

    private fun importScreen(): View {
        val s = screen("Import")
        val body = vbox().apply { setPadding(0, dp(12), 0, dp(12)) }
        val p = pending
        val card = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            background = shape(C_S1, 16, 1, C_LINE)
            setPadding(dp(14), dp(14), dp(10), dp(14))
        }
        val col = vbox()
        col.addView(tv(p?.fileName ?: "No file chosen", 15f, C_TXT, true))
        col.addView(tv(if (p == null) "Pick a Contacts.zip made by Carry" else "${p.cards.size} contacts, ${p.audioCount} ringtones", 12f, C_MUT))
        card.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
        card.addView(Button(this).apply {
            text = if (p == null) "Choose" else "Change"
            isAllCaps = false
            setTextColor(C_ACC)
            typeface = Typeface.DEFAULT_BOLD
            background = null
            setOnClickListener { pick() }
        })
        body.addView(pad16(card, 0, 12))
        if (p != null) {
            body.addView(infoRow("Contacts file (.vcf)", "${p.cards.size} contacts", false))
            body.addView(infoRow("Ringtone audio", "${p.audioCount} files", false))
            body.addView(infoRow("Ringtone map", if (p.map.isNotEmpty() || p.audioCount == 0) "Found" else "Missing", p.map.isNotEmpty()))
        }
        body.addView(pad16(tv("Android will ask for permission to write contacts and save ringtones.", 13f, C_TXT).apply {
            background = shape(C_S1, 14)
            setPadding(dp(14), dp(14), dp(14), dp(14))
        }, 12, 12))
        body.addView(
            button(if (busy) "Importing…" else "Import contacts", true, p != null && !busy) { runImport() },
            LinearLayout.LayoutParams(-1, dp(52)).apply { setMargins(dp(16), 0, dp(16), dp(12)) }
        )
        if (busy || progressMax > 0) {
            body.addView(ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = progressMax.coerceAtLeast(1)
                progress = progressNow
                progressTintList = ColorStateList.valueOf(C_ACC)
                progressBackgroundTintList = ColorStateList.valueOf(C_S2)
            }, LinearLayout.LayoutParams(-1, dp(8)).apply { setMargins(dp(16), 0, dp(16), dp(4)) })
        }
        if (importMsg.isNotEmpty()) body.addView(pad16(tv(importMsg, 13f, C_MUT), 4, 0))
        s.addView(scroll(body))
        return s
    }

    private fun infoRow(label: String, right: String, ok: Boolean): View {
        val r = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(16), dp(14), dp(16), dp(14)) }
        r.addView(tv(label, 15f), LinearLayout.LayoutParams(0, -2, 1f))
        r.addView(tv(if (ok) "✓ $right" else right, 14f, if (ok) C_OK else C_MUT))
        return r
    }

    private fun pick() {
        startActivityForResult(
            Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
                putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream"))
            }, REQ_PICK
        )
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_PICK || resultCode != RESULT_OK) return
        val uri: Uri = data?.data ?: return
        importMsg = "Reading the zip…"
        show()
        thread {
            try {
                val p = Store.readZip(contentResolver, uri, cacheDir)
                runOnUiThread { pending = p; importMsg = ""; progressMax = 0; show() }
            } catch (e: Exception) {
                runOnUiThread { pending = null; importMsg = e.message ?: "Could not read that file."; show() }
            }
        }
    }

    private fun runImport() {
        val p = pending ?: return
        if (!hasPerms()) { askPerms(); return }
        busy = true
        progressNow = 0
        progressMax = p.cards.size
        importMsg = ""
        show()
        thread {
            val result = Store.importAll(contentResolver, p) { done, total ->
                runOnUiThread { progressNow = done; progressMax = total; if (tab == 1) show() }
            }
            Store.saveRows(prefs, result)
            runOnUiThread {
                busy = false
                pending = null
                progressMax = 0
                rows = result
                val ok = result.count { !it.skipped && it.check.complete }
                importMsg = "Done: $ok of ${result.size} complete. See Verify."
                loaded = false
                if (hasPerms()) loadContacts()
                tab = 2
                filter = 0
                show()
            }
        }
    }

    // ---------- 3. Verify ----------

    private fun verifyScreen(): View {
        val s = screen("Verify")
        if (rows.isEmpty()) {
            s.addView(tv("Nothing to verify yet. Import a Contacts.zip first.", 14f, C_MUT).apply { setPadding(dp(16), dp(24), dp(16), 0) })
            return s
        }
        val complete = rows.count { !it.skipped && it.check.complete }
        val missing = rows.size - complete
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = shape(C_S1, 16)
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        card.addView(tv("$complete of ${rows.size} complete", 22f, C_TXT, true))
        card.addView(tv(if (missing == 0) "Every contact has name, number and ringtone" else "$missing need attention", 13f, if (missing == 0) C_OK else C_BAD))
        s.addView(card, LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(16), dp(12), dp(16), dp(8)) })

        val tabs = LinearLayout(this)
        val labels = listOf("All ${rows.size}", "Complete $complete", "Missing $missing")
        for (i in labels.indices) {
            tabs.addView(Button(this).apply {
                text = labels[i]
                isAllCaps = false
                textSize = 13f
                typeface = Typeface.DEFAULT_BOLD
                stateListAnimator = null
                background = if (i == filter) shape(C_S2, 20) else null
                setTextColor(if (i == filter) C_ACC else C_MUT)
                setOnClickListener { filter = i; show() }
            }, LinearLayout.LayoutParams(0, dp(44), 1f))
        }
        s.addView(tabs, LinearLayout.LayoutParams(-1, dp(44)).apply { setMargins(dp(16), 0, dp(16), dp(4)) })

        val list = vbox()
        val shown = rows.filter { filter == 0 || (filter == 1) == (!it.skipped && it.check.complete) }
        for (r in shown) {
            val row = vbox().apply { setPadding(dp(16), dp(10), dp(16), dp(10)) }
            row.addView(tv(r.name, 16f, C_TXT, true))
            if (r.skipped) row.addView(tv("Skipped: ${r.reason}", 12f, C_BAD))
            else if (r.reason.isNotEmpty()) row.addView(tv(r.reason, 12f, C_MUT))
            val pills = LinearLayout(this)
            pills.addView(pill("Name", r.check.name))
            pills.addView(pill("Number", r.check.number))
            pills.addView(pill("Ringtone", r.check.ringtone))
            for (k in 0 until pills.childCount) {
                pills.getChildAt(k).layoutParams = LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(6); topMargin = dp(6) }
            }
            row.addView(pills)
            list.addView(row)
        }
        s.addView(scroll(list))
        s.addView(
            button("Re-check all", false, !busy && hasPerms()) { recheck() },
            LinearLayout.LayoutParams(-1, dp(48)).apply { setMargins(dp(16), dp(8), dp(16), dp(8)) }
        )
        return s
    }

    private fun recheck() {
        busy = true
        thread {
            val updated = rows.map { r ->
                if (r.skipped) r else Store.verify(contentResolver, r.id).let { chk -> Row(r.id, r.name, r.number, chk, false, if (chk.complete) "" else r.reason) }
            }
            Store.saveRows(prefs, updated)
            runOnUiThread { busy = false; rows = updated; show() }
        }
    }

    // ---------- 4. Settings ----------

    private fun settingsScreen(): View {
        val s = screen("Settings")
        val body = vbox()
        body.addView(switchRow("Include ringtone audio", "Adds the sound files to the ZIP", "audio"))
        body.addView(switchRow("Also save a plain .vcf", "For other phones: names and numbers", "vcf"))
        val loc = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(10), dp(16), dp(10)) }
        loc.addView(tv("Save location", 15f))
        loc.addView(tv("Downloads", 12f, C_MUT))
        body.addView(loc)
        body.addView(pad16(tv("UPDATES", 12f, C_MUT, true).apply { letterSpacing = 0.08f }, 20, 6))
        body.addView(
            button("Open GitHub Releases", false) {
                try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(RELEASES))) }
                catch (e: Exception) { Toast.makeText(this, "No browser found", Toast.LENGTH_SHORT).show() }
            },
            LinearLayout.LayoutParams(-1, dp(52)).apply { setMargins(dp(16), dp(4), dp(16), dp(8)) }
        )
        body.addView(pad16(tv("The app stays offline. Updates are installed only from GitHub.", 12f, C_MUT), 0, 12))
        val ver = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(16), dp(14), dp(16), dp(14)) }
        ver.addView(tv("Version", 15f), LinearLayout.LayoutParams(0, -2, 1f))
        ver.addView(tv(version(), 14f))
        body.addView(ver)
        s.addView(scroll(body))
        return s
    }

    private fun switchRow(title: String, sub: String, key: String): View {
        val r = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(16), dp(10), dp(16), dp(10)) }
        val col = vbox()
        col.addView(tv(title, 15f))
        col.addView(tv(sub, 12f, C_MUT))
        r.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
        r.addView(Switch(this).apply {
            isChecked = prefs.getBoolean(key, true)
            contentDescription = title
            thumbTintList = ColorStateList.valueOf(C_TXT)
            trackTintList = ColorStateList.valueOf(C_ACC)
            setOnCheckedChangeListener { _, on -> prefs.edit().putBoolean(key, on).apply() }
        })
        return r
    }
}
