package ch.novusopus.claustrum.ui

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.TimePickerDialog
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import ch.novusopus.claustrum.Locker
import ch.novusopus.claustrum.R
import ch.novusopus.claustrum.block.Condition
import ch.novusopus.claustrum.block.LatLon
import ch.novusopus.claustrum.block.Period
import ch.novusopus.claustrum.block.Rules
import ch.novusopus.claustrum.block.RulesJson
import ch.novusopus.claustrum.block.Schedule
import ch.novusopus.claustrum.block.Sites
import ch.novusopus.claustrum.block.TargetMode
import ch.novusopus.claustrum.block.Templates
import ch.novusopus.claustrum.block.TimeWindow
import ch.novusopus.claustrum.guard.Apps
import ch.novusopus.claustrum.guard.Health
import ch.novusopus.claustrum.guard.RulesStore
import ch.novusopus.claustrum.guard.Signals
import ch.novusopus.claustrum.ui.Ui.add
import ch.novusopus.claustrum.ui.Ui.note
import java.time.DayOfWeek
import java.util.Locale
import java.util.UUID

/**
 * Edits one schedule as a draft; nothing changes until "Speichern". While
 * locked in Strict Mode the save is refused if it loosens anything
 * ([RulesStore.update]), and the screen says what and why. A new schedule
 * may start from a [Templates.Kind].
 *
 * The location permission is asked for here, and only here: when a place
 * or Wi-Fi condition is added.
 */
class ScheduleEditActivity : Activity() {

    companion object {
        private const val EXTRA_ID = "id"
        private const val EXTRA_TEMPLATE = "template"
        private const val PICK_APPS = 1
        private const val REQUEST_LOCATION = 11
        private const val REQUEST_BACKGROUND = 12
        val ICONS = listOf("📵", "🌙", "💼", "📚", "🎮", "🍽️", "🧘", "⏰", "🔒", "📱")

        fun intent(context: Context, id: String?, template: Templates.Kind? = null): Intent =
            Intent(context, ScheduleEditActivity::class.java).putExtra(EXTRA_ID, id).putExtra(EXTRA_TEMPLATE, template?.name)
    }

    private lateinit var draft: Schedule
    private var isNew = true
    /** A place or Wi-Fi condition waiting for the location permission. */
    private var afterLocation: (() -> Unit)? = null

    private lateinit var nameInput: EditText
    private lateinit var iconRow: LinearLayout
    private lateinit var enabledSwitch: Switch
    private lateinit var appsButton: Button
    private lateinit var appsText: TextView
    private lateinit var sitesButton: Button
    private lateinit var sitesText: TextView
    private lateinit var keywordsButton: Button
    private lateinit var keywordsText: TextView
    private lateinit var unsupportedBox: CheckBox
    private lateinit var unsupportedText: TextView
    private lateinit var launchBox: CheckBox
    private lateinit var notificationsBox: CheckBox
    private lateinit var conditionsBox: LinearLayout
    private lateinit var message: TextView
    private lateinit var saveButton: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val scheduleId = intent.getStringExtra(EXTRA_ID)
        val existing = scheduleId?.let { wanted -> RulesStore.get(this).schedules.firstOrNull { it.id == wanted } }
        isNew = existing == null
        val template = intent.getStringExtra(EXTRA_TEMPLATE)?.let { name -> Templates.Kind.entries.firstOrNull { it.name == name } }
        draft = existing
            ?: template?.let { Templates.schedule(it, UUID.randomUUID().toString(), getString(templateName(it)), Apps.launchable(this)) }
            ?: Schedule(UUID.randomUUID().toString(), getString(R.string.edit_name_default), ICONS.first())

        val page = Ui.page(this, getString(if (isNew) R.string.edit_title_new else R.string.edit_title))

        page.add(Ui.text(this, getString(R.string.edit_name), bold = true), topDp = 16)
        nameInput = page.add(EditText(this).apply {
            setText(draft.name)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            isSingleLine = true
        }) as EditText

        page.add(Ui.text(this, getString(R.string.edit_icon), bold = true), topDp = 16)
        iconRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        page.add(HorizontalScrollView(this).apply { addView(iconRow) })

        enabledSwitch = page.add(Switch(this).apply {
            setText(R.string.edit_enabled)
            isChecked = draft.enabled
            setOnCheckedChangeListener { _, checked -> draft = draft.copy(enabled = checked) }
        }, topDp = 16) as Switch

        page.add(Ui.text(this, getString(R.string.edit_mode), bold = true), topDp = 16)
        val modes = RadioGroup(this)
        val block = RadioButton(this).apply { id = View.generateViewId(); setText(R.string.edit_mode_block) }
        val allow = RadioButton(this).apply { id = View.generateViewId(); setText(R.string.edit_mode_allow) }
        modes.addView(block)
        modes.addView(allow)
        modes.check(if (draft.mode == TargetMode.ALLOW_LISTED) allow.id else block.id)
        modes.setOnCheckedChangeListener { _, checked ->
            draft = draft.copy(mode = if (checked == allow.id) TargetMode.ALLOW_LISTED else TargetMode.BLOCK_LISTED)
        }
        page.add(modes)

        appsButton = page.add(Ui.button(this, "") {
            startActivityForResult(AppPickerActivity.intent(this, draft.apps), PICK_APPS)
        }, topDp = 8, wrap = true) as Button
        appsText = page.add(Ui.small(this)) as TextView

        page.add(Ui.text(this, getString(R.string.edit_web), bold = true), topDp = 24)
        page.add(Ui.small(this, getString(R.string.edit_web_explain)), topDp = 2)
        sitesButton = page.add(Ui.button(this, "") { editSites() }, topDp = 8, wrap = true) as Button
        sitesText = page.add(Ui.small(this)) as TextView
        keywordsButton = page.add(Ui.button(this, "") { editKeywords() }, topDp = 8, wrap = true) as Button
        keywordsText = page.add(Ui.small(this)) as TextView
        unsupportedBox = page.add(CheckBox(this).apply {
            setText(R.string.edit_unsupported)
            isChecked = draft.blockUnsupportedBrowsers
            setOnCheckedChangeListener { _, checked -> draft = draft.copy(blockUnsupportedBrowsers = checked) }
        }, topDp = 8) as CheckBox
        unsupportedText = page.add(Ui.small(this)) as TextView

        page.add(Ui.text(this, getString(R.string.edit_what), bold = true), topDp = 24)
        launchBox = page.add(CheckBox(this).apply {
            setText(R.string.edit_block_launch)
            isChecked = draft.blockLaunch
            setOnCheckedChangeListener { _, checked -> draft = draft.copy(blockLaunch = checked) }
        }) as CheckBox
        notificationsBox = page.add(CheckBox(this).apply {
            setText(R.string.edit_block_notifications)
            isChecked = draft.blockNotifications
            setOnCheckedChangeListener { _, checked -> draft = draft.copy(blockNotifications = checked) }
        }) as CheckBox
        page.add(Ui.small(this, getString(R.string.edit_block_notifications_explain)), topDp = 2)

        page.add(Ui.text(this, getString(R.string.edit_conditions), bold = true), topDp = 24)
        page.add(Ui.small(this, getString(R.string.edit_conditions_explain)), topDp = 2)
        conditionsBox = page.add(LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }) as LinearLayout
        page.add(Ui.button(this, getString(R.string.edit_condition_add), borderless = true) { addCondition() }, wrap = true)

        message = page.add(Ui.text(this).apply { setTextColor(Ui.errorColor(context)) }, topDp = 16) as TextView
        message.note(null)
        saveButton = page.add(Ui.button(this, getString(R.string.edit_save)) { save() }, topDp = 16, wrap = true) as Button
        if (!isNew) {
            page.add(Ui.button(this, getString(R.string.edit_delete), borderless = true) { confirmDelete() }.apply {
                setTextColor(Ui.errorColor(context))
            }, topDp = 24, wrap = true)
        }
        renderIcons()
        renderApps()
        renderWeb()
        renderConditions()
    }

    private fun templateName(kind: Templates.Kind) = when (kind) {
        Templates.Kind.WORK -> R.string.template_work
        Templates.Kind.NIGHT -> R.string.template_night
        Templates.Kind.SOCIAL -> R.string.template_social
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_LOCATION) {
            val then = afterLocation
            afterLocation = null
            if (Signals.hasLocationPermission(this)) then?.invoke() else message.note(getString(R.string.location_denied))
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == PICK_APPS && resultCode == RESULT_OK) {
            AppPickerActivity.result(data)?.let { draft = draft.copy(apps = it) }
            renderApps()
        }
    }

    private fun renderIcons() {
        iconRow.removeAllViews()
        for (icon in ICONS) {
            iconRow.addView(Button(this, null, android.R.attr.borderlessButtonStyle).apply {
                text = icon
                textSize = 22f
                alpha = if (icon == draft.icon) 1f else 0.35f
                minWidth = Ui.dp(context, 48)
                setOnClickListener {
                    draft = draft.copy(icon = icon)
                    renderIcons()
                }
            })
        }
    }

    private fun renderApps() {
        appsButton.text = getString(R.string.edit_apps, draft.apps.size)
        val labels = draft.apps.map { Apps.label(this, it) }.sortedWith(String.CASE_INSENSITIVE_ORDER)
        appsText.text = if (labels.isEmpty()) getString(R.string.edit_apps_none) else labels.joinToString(", ")
    }

    private fun renderWeb() {
        sitesButton.text = getString(R.string.edit_sites, draft.sites.size)
        sitesText.note(draft.sites.sorted().joinToString(", ").ifEmpty { null })
        keywordsButton.text = getString(R.string.edit_keywords, draft.keywords.size)
        keywordsText.note(draft.keywords.sorted().joinToString(", ").ifEmpty { null })
        val others = Apps.unsupportedBrowsers(this).map { Apps.label(this, it) }.sortedWith(String.CASE_INSENSITIVE_ORDER)
        unsupportedText.text = if (others.isEmpty()) {
            getString(R.string.edit_unsupported_none)
        } else {
            getString(R.string.edit_unsupported_list, others.joinToString(", "))
        }
    }

    /** One per line; what isn't a domain is shown back and not taken. */
    private fun editSites() = editList(
        title = getString(R.string.edit_sites_title),
        hint = getString(R.string.edit_sites_hint),
        current = draft.sites,
        parse = Sites::normalize,
        invalid = R.string.edit_sites_invalid,
    ) { draft = draft.copy(sites = it); renderWeb() }

    private fun editKeywords() = editList(
        title = getString(R.string.edit_keywords_title),
        hint = getString(R.string.edit_keywords_hint),
        current = draft.keywords,
        parse = Sites::normalizeKeyword,
        invalid = R.string.edit_keywords_invalid,
    ) { draft = draft.copy(keywords = it); renderWeb() }

    private fun editList(
        title: String,
        hint: String,
        current: Set<String>,
        parse: (String) -> String?,
        invalid: Int,
        done: (Set<String>) -> Unit,
    ) {
        val view = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = Ui.dp(context, 20)
            setPadding(pad, pad / 2, pad, 0)
        }
        view.add(Ui.small(this, hint))
        val input = view.add(EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            minLines = 4
            gravity = Gravity.TOP
            setText(current.sorted().joinToString("\n"))
        }) as EditText
        val error = view.add(Ui.small(this).apply { setTextColor(Ui.errorColor(context)) }) as TextView
        error.note(null)
        val dialog = AlertDialog.Builder(this)
            .setTitle(title)
            .setView(android.widget.ScrollView(this).apply { addView(view) })
            .setPositiveButton(R.string.ok, null)
            .setNegativeButton(R.string.cancel, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val lines = input.text.split('\n', ',').map { it.trim() }.filter { it.isNotEmpty() }
                val bad = lines.filter { parse(it) == null }
                if (bad.isNotEmpty()) {
                    error.note(getString(invalid, bad.joinToString(", ")))
                } else {
                    done(lines.mapNotNullTo(sortedSetOf(), parse))
                    dialog.dismiss()
                }
            }
        }
        dialog.show()
    }

    private fun renderConditions() {
        conditionsBox.removeAllViews()
        draft.conditions.forEachIndexed { index, condition ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            row.addView(Ui.text(this, "• " + Texts.condition(this, condition)), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            if (condition != Condition.Always) {
                row.addView(Ui.button(this, getString(R.string.edit_condition_change), borderless = true) {
                    edit(condition) { changed -> replaceCondition(index, changed) }
                })
            }
            if (draft.conditions.size > 1) {
                row.addView(Ui.button(this, getString(R.string.edit_condition_remove), borderless = true) {
                    draft = draft.copy(conditions = draft.conditions.filterIndexed { i, _ -> i != index })
                    renderConditions()
                })
            }
            conditionsBox.add(row, topDp = 4)
        }
    }

    private fun replaceCondition(index: Int, condition: Condition) {
        draft = draft.copy(conditions = draft.conditions.mapIndexed { i, c -> if (i == index) condition else c })
        renderConditions()
    }

    private fun addCondition() {
        val kinds = arrayOf(
            getString(R.string.cond_time), getString(R.string.cond_usage), getString(R.string.cond_launches),
            getString(R.string.cond_place), getString(R.string.cond_wifi), getString(R.string.cond_always),
        )
        AlertDialog.Builder(this).setTitle(R.string.edit_condition_add).setItems(kinds) { _, which ->
            val template = when (which) {
                0 -> Condition.Time(DayOfWeek.entries.take(5).toSet(), listOf(TimeWindow(9 * 60, 17 * 60)))
                1 -> Condition.UsageLimit(30, Period.DAY)
                2 -> Condition.LaunchLimit(5, Period.DAY)
                3 -> Condition.Place(LatLon(0.0, 0.0), 200)
                4 -> Condition.Wifi(emptySet())
                else -> Condition.Always
            }
            val add = { c: Condition ->
                // "Immer" alone plus something else is just the something else.
                val rest = draft.conditions.filter { it != Condition.Always }
                draft = draft.copy(conditions = if (c == Condition.Always && rest.isNotEmpty()) draft.conditions else rest + c)
                renderConditions()
                if (c is Condition.Place || c is Condition.Wifi) askBackgroundLocation()
            }
            when (template) {
                Condition.Always -> add(template)
                is Condition.Place, is Condition.Wifi -> withLocation { edit(template, add) }
                else -> edit(template, add)
            }
        }.show()
    }

    private fun edit(condition: Condition, done: (Condition) -> Unit) = when (condition) {
        is Condition.Time -> editTime(condition, done)
        is Condition.UsageLimit -> editLimit(getString(R.string.cond_usage), getString(R.string.dlg_minutes), condition.minutes, condition.period) { n, p ->
            done(Condition.UsageLimit(n, p))
        }
        is Condition.LaunchLimit -> editLimit(getString(R.string.cond_launches), getString(R.string.dlg_count), condition.count, condition.period) { n, p ->
            done(Condition.LaunchLimit(n, p))
        }
        is Condition.Place -> withLocation { editPlace(condition, done) }
        is Condition.Wifi -> withLocation { editWifi(condition, done) }
        Condition.Always -> done(condition)
    }

    /** Runs [then] once Claustrum may use the location (asking for it now if not). */
    private fun withLocation(then: () -> Unit) {
        if (Signals.hasLocationPermission(this)) return then()
        afterLocation = then
        requestPermissions(
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION), REQUEST_LOCATION,
        )
    }

    /** The guard looks in the background: "Allow all the time". Android shows that choice on its own page. */
    private fun askBackgroundLocation() {
        if (Signals.hasBackgroundLocation(this)) return
        AlertDialog.Builder(this)
            .setTitle(R.string.location_background_title)
            .setMessage(R.string.location_background_text)
            .setPositiveButton(R.string.location_background_open) { _, _ ->
                requestPermissions(arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION), REQUEST_BACKGROUND)
            }
            .setNegativeButton(R.string.later, null)
            .show()
    }

    private fun dialogColumn() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        val pad = Ui.dp(context, 20)
        setPadding(pad, pad / 2, pad, 0)
    }

    private fun decimalInput(value: String) = EditText(this).apply {
        inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL or InputType.TYPE_NUMBER_FLAG_SIGNED
        setText(value)
    }

    /** A circle without a map: here (or typed coordinates), a radius, inside or outside. */
    private fun editPlace(start: Condition.Place, done: (Condition) -> Unit) {
        val view = dialogColumn()
        val fresh = start.center == LatLon(0.0, 0.0)
        val shownLat = if (fresh) "" else String.format(Locale.ROOT, "%.5f", start.center.lat)
        val shownLon = if (fresh) "" else String.format(Locale.ROOT, "%.5f", start.center.lon)
        view.add(Ui.small(this, getString(R.string.dlg_place_explain)))
        view.add(Ui.small(this, getString(R.string.dlg_place_lat)), topDp = 8)
        val lat = view.add(decimalInput(shownLat)) as EditText
        view.add(Ui.small(this, getString(R.string.dlg_place_lon)))
        val lon = view.add(decimalInput(shownLon)) as EditText
        val found = view.add(Ui.small(this)) as TextView
        found.note(null)
        val here = view.add(Ui.button(this, getString(R.string.dlg_place_here), borderless = true) { button ->
            button.isEnabled = false
            found.note(getString(R.string.dlg_place_locating))
            Signals.locateOnce(this) { location ->
                button.isEnabled = true
                if (location == null) {
                    found.note(getString(if (Signals.locationEnabled(this)) R.string.dlg_place_none else R.string.dlg_place_off))
                } else {
                    lat.setText(String.format(Locale.ROOT, "%.5f", location.latitude))
                    lon.setText(String.format(Locale.ROOT, "%.5f", location.longitude))
                    found.note(getString(R.string.dlg_place_accuracy, location.accuracy.toInt()))
                }
            }
        }, wrap = true)
        if (fresh) here.post { here.performClick() }
        view.add(Ui.small(this, getString(R.string.dlg_place_radius)), topDp = 8)
        val radius = view.add(EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(String.format(Locale.ROOT, "%d", start.radiusM))
        }) as EditText
        val sides = RadioGroup(this)
        val inside = RadioButton(this).apply { id = View.generateViewId(); setText(R.string.dlg_place_inside) }
        val outside = RadioButton(this).apply { id = View.generateViewId(); setText(R.string.dlg_place_outside) }
        sides.addView(inside)
        sides.addView(outside)
        sides.check(if (start.inside) inside.id else outside.id)
        view.add(sides, topDp = 8)
        val unknown = view.add(CheckBox(this).apply {
            setText(R.string.dlg_unknown_location)
            isChecked = start.unknownHolds
        }) as CheckBox
        val error = view.add(Ui.small(this).apply { setTextColor(Ui.errorColor(context)) }) as TextView
        error.note(null)

        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.cond_place)
            .setView(android.widget.ScrollView(this).apply { addView(view) })
            .setPositiveButton(R.string.ok, null)
            .setNegativeButton(R.string.cancel, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val la = lat.text.toString().replace(',', '.').toDoubleOrNull()
                val lo = lon.text.toString().replace(',', '.').toDoubleOrNull()
                val r = radius.text.toString().toIntOrNull()
                when {
                    la == null || lo == null || la !in -90.0..90.0 || lo !in -180.0..180.0 ->
                        error.note(getString(R.string.dlg_place_bad_coordinates))
                    r == null || r !in RulesJson.PLACE_RADIUS_MIN..RulesJson.PLACE_RADIUS_MAX ->
                        error.note(getString(R.string.dlg_place_bad_radius, RulesJson.PLACE_RADIUS_MIN, RulesJson.PLACE_RADIUS_MAX))
                    else -> {
                        // Untouched fields keep the stored point exactly: Strict Mode compares without tolerance.
                        val same = !fresh && lat.text.toString() == shownLat && lon.text.toString() == shownLon
                        val center = if (same) start.center else LatLon(la, lo)
                        done(Condition.Place(center, r, inside = sides.checkedRadioButtonId == inside.id, unknownHolds = unknown.isChecked))
                        dialog.dismiss()
                    }
                }
            }
        }
        dialog.show()
    }

    /** Network names, one per line, exactly as they're spelled; "this network" fills in the current one. */
    private fun editWifi(start: Condition.Wifi, done: (Condition) -> Unit) {
        val view = dialogColumn()
        view.add(Ui.small(this, getString(R.string.dlg_wifi_explain)))
        val input = view.add(EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            minLines = 3
            gravity = Gravity.TOP
            setText(start.ssids.sorted().joinToString("\n"))
        }, topDp = 8) as EditText
        val found = view.add(Ui.small(this)) as TextView
        found.note(null)
        val current = view.add(Ui.button(this, getString(R.string.dlg_wifi_current), borderless = true) { button ->
            button.isEnabled = false
            Signals.readWifiOnce(this) { names ->
                button.isEnabled = true
                when {
                    names == null -> found.note(getString(R.string.dlg_wifi_unknown))
                    names.isEmpty() -> found.note(getString(R.string.dlg_wifi_none))
                    else -> {
                        val have = input.text.split('\n').map { it.trim() }.filter { it.isNotEmpty() }
                        // Network names, one per line: data, not a sentence to translate.
                        val lines = (have + names.filter { it !in have }).joinToString("\n")
                        input.setText(lines)
                        found.note(null)
                    }
                }
            }
        }, wrap = true)
        if (start.ssids.isEmpty()) current.post { current.performClick() }
        val unknown = view.add(CheckBox(this).apply {
            setText(R.string.dlg_unknown_wifi)
            isChecked = start.unknownHolds
        }) as CheckBox
        val error = view.add(Ui.small(this).apply { setTextColor(Ui.errorColor(context)) }) as TextView
        error.note(null)
        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.cond_wifi)
            .setView(android.widget.ScrollView(this).apply { addView(view) })
            .setPositiveButton(R.string.ok, null)
            .setNegativeButton(R.string.cancel, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                // Names are taken as written (case and inner spaces matter), only line ends trimmed.
                val names = input.text.split('\n').map { it.trim() }.filter { it.isNotEmpty() }.toSet()
                if (names.isEmpty()) {
                    error.note(getString(R.string.dlg_wifi_empty))
                } else {
                    done(Condition.Wifi(names, unknown.isChecked))
                    dialog.dismiss()
                }
            }
        }
        dialog.show()
    }

    private fun editTime(start: Condition.Time, done: (Condition) -> Unit) {
        val days = start.days.toMutableSet()
        val windows = start.windows.toMutableList()
        val view = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = Ui.dp(context, 20)
            setPadding(pad, pad / 2, pad, 0)
        }
        val dayRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for (d in DayOfWeek.entries) {
            dayRow.addView(CheckBox(this).apply {
                text = Texts.day(d)
                isChecked = d in days
                setOnCheckedChangeListener { _, checked -> if (checked) days += d else days -= d }
            })
        }
        view.addView(HorizontalScrollView(this).apply { addView(dayRow) })
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        view.add(list, topDp = 8)
        lateinit var renderWindows: () -> Unit
        renderWindows = {
            list.removeAllViews()
            windows.forEachIndexed { i, w ->
                val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
                row.addView(Ui.button(this, Texts.window(w), borderless = true) {
                    pickWindow(w) { changed -> windows[i] = changed; renderWindows() }
                }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                row.addView(Ui.button(this, "✕", borderless = true) { windows.removeAt(i); renderWindows() })
                list.addView(row)
            }
        }
        renderWindows()
        view.add(Ui.button(this, getString(R.string.dlg_time_add), borderless = true) {
            pickWindow(TimeWindow(18 * 60, 22 * 60)) { windows += it; renderWindows() }
        }, wrap = true)
        view.add(Ui.small(this, getString(R.string.dlg_time_hint)), topDp = 8)
        val error = view.add(Ui.small(this).apply { setTextColor(Ui.errorColor(context)) }) as TextView
        error.note(null)

        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.cond_time)
            .setView(android.widget.ScrollView(this).apply { addView(view) })
            .setPositiveButton(R.string.ok, null)
            .setNegativeButton(R.string.cancel, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                if (days.isEmpty() || windows.isEmpty()) {
                    error.note(getString(R.string.edit_invalid_time))
                } else {
                    done(Condition.Time(days.toSet(), windows.toList()))
                    dialog.dismiss()
                }
            }
        }
        dialog.show()
    }

    /** Start, then end; an end at or before the start runs past midnight. */
    private fun pickWindow(start: TimeWindow, done: (TimeWindow) -> Unit) {
        TimePickerDialog(this, { _, h1, m1 ->
            TimePickerDialog(this, { _, h2, m2 ->
                done(TimeWindow(h1 * 60 + m1, h2 * 60 + m2))
            }, start.endMinute / 60 % 24, start.endMinute % 60, true).apply { setTitle(R.string.dlg_time_end) }.show()
        }, start.startMinute / 60, start.startMinute % 60, true).apply { setTitle(R.string.dlg_time_start) }.show()
    }

    private fun editLimit(title: String, unit: String, value: Int, period: Period, done: (Int, Period) -> Unit) {
        val view = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = Ui.dp(context, 20)
            setPadding(pad, pad / 2, pad, 0)
        }
        view.add(Ui.small(this, unit))
        val number = view.add(EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(String.format(Locale.ROOT, "%d", value))
            setSelection(text.length)
        }) as EditText
        val periods = RadioGroup(this)
        val hourly = RadioButton(this).apply { id = View.generateViewId(); text = Texts.period(context, Period.HOUR) }
        val daily = RadioButton(this).apply { id = View.generateViewId(); text = Texts.period(context, Period.DAY) }
        periods.addView(hourly)
        periods.addView(daily)
        periods.check(if (period == Period.HOUR) hourly.id else daily.id)
        view.add(periods, topDp = 8)
        AlertDialog.Builder(this)
            .setTitle(title)
            .setView(view)
            .setPositiveButton(R.string.ok) { _, _ ->
                val n = number.text.toString().toIntOrNull()?.coerceIn(1, 1440) ?: value
                done(n, if (periods.checkedRadioButtonId == hourly.id) Period.HOUR else Period.DAY)
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun save() {
        val name = nameInput.text.toString().trim().ifEmpty { getString(R.string.edit_name_default) }
        val schedule = draft.copy(name = name)
        if (!schedule.targetsSomething) {
            message.note(getString(R.string.edit_no_targets))
            return
        }
        if (!schedule.blockLaunch && !schedule.blockNotifications) {
            message.note(getString(R.string.edit_nothing_blocked))
            return
        }
        apply { rules ->
            val exists = rules.schedules.any { it.id == schedule.id }
            rules.copy(schedules = if (exists) rules.schedules.map { if (it.id == schedule.id) schedule else it } else rules.schedules + schedule)
        }
    }

    private fun confirmDelete() {
        AlertDialog.Builder(this)
            .setMessage(R.string.edit_delete)
            .setPositiveButton(R.string.edit_delete) { _, _ ->
                apply { rules -> rules.copy(schedules = rules.schedules.filter { it.id != draft.id }) }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun apply(change: (Rules) -> Rules) {
        saveButton.isEnabled = false
        Locker.run({ RulesStore.update(applicationContext, change) }) { result ->
            saveButton.isEnabled = true
            result.onSuccess {
                when (it) {
                    RulesStore.Result.Saved -> {
                        if (draft.blockNotifications && !Health.listenerEnabled(this)) {
                            Toast.makeText(this, R.string.edit_saved_needs_listener, Toast.LENGTH_LONG).show()
                        }
                        finish()
                    }
                    is RulesStore.Result.NeedsCode -> message.note(Texts.needsCode(this, it.loosenings))
                    RulesStore.Result.Unreadable -> message.note(getString(R.string.rules_unreadable))
                }
            }.onFailure { message.note(getString(R.string.unexpected_error)) }
        }
    }
}
