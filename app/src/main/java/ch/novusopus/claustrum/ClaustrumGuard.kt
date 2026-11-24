package ch.novusopus.claustrum

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.app.admin.DevicePolicyManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.widget.Toast
import ch.novusopus.claustrum.block.Engine
import ch.novusopus.claustrum.block.Periods
import ch.novusopus.claustrum.block.UsageTracker
import ch.novusopus.claustrum.block.Verdict
import ch.novusopus.claustrum.block.Warning
import ch.novusopus.claustrum.guard.Apps
import ch.novusopus.claustrum.guard.BlockText
import ch.novusopus.claustrum.guard.DetectionRules
import ch.novusopus.claustrum.guard.Inspector
import ch.novusopus.claustrum.guard.Notifier
import ch.novusopus.claustrum.guard.RulesStore
import ch.novusopus.claustrum.guard.Screen
import ch.novusopus.claustrum.guard.ScreenMatcher
import ch.novusopus.claustrum.guard.SecureSettings
import ch.novusopus.claustrum.guard.Usage
import ch.novusopus.claustrum.guard.WindowSnapshot
import java.time.Duration
import java.time.Instant
import java.time.ZonedDateTime

/**
 * The guard: Claustrum's one accessibility service. It
 *  - sees which app is in front, counts its time (screen on only) and its opens,
 *  - while locked, blocks apps that a schedule or the Quick Block blocks
 *    (block screen) and bounces protected Settings screens to the home screen,
 *  - while locked, puts Private DNS back the moment it changes (Guard mode,
 *    with WRITE_SECURE_SETTINGS),
 *  - warns a minute before a usage limit runs out.
 * The unlock window pauses everything but the counting. Its class name is
 * stored in Settings as the enabled service: it must never change.
 */
class ClaustrumGuard : AccessibilityService() {

    companion object {
        private const val TICK_MS = 30_000L
        private const val CONTENT_DELAY_MS = 250L
        private const val BOUNCE_GAP_MS = 800L
        private const val TOAST_GAP_MS = 2_000L
        private const val REBLOCK_GAP_MS = 1_500L
        private const val REPEAT_BLOCK_MS = 6_000L
        private const val SEEN_EVERY_MS = 10 * 60_000L
        private const val MAX_NODES = 400
        private const val MAX_RECHECK_MS = 30 * 60_000L

        /** Connected and working in this process. */
        @Volatile var running = false
            private set

        fun component(context: Context) = ComponentName(context, ClaustrumGuard::class.java)
    }

    private class Win(val window: AccessibilityWindowInfo?, val root: AccessibilityNodeInfo, val pkg: String)

    private val main = Handler(Looper.getMainLooper())
    private val tracker = UsageTracker()
    // A picture-in-picture window accrues time on its own (it can't be covered by the block screen, but it counts).
    private val pipTracker = UsageTracker()
    private lateinit var store: Store
    private lateinit var usage: Usage
    private var self = ""

    private val classes = HashMap<Int, String>()
    private val stateTexts = HashMap<Int, List<String>>()
    private var interactive = true
    private var soonPending = false
    private var blockedPkg: String? = null
    private var blockedAt = 0L
    private var bouncedAt = Long.MIN_VALUE / 2
    private var toastAt = Long.MIN_VALUE / 2
    private var seenAt = 0L
    private val warned = LinkedHashSet<String>()

    private val soon = Runnable { soonPending = false; evaluate() }
    private val recheck = Runnable { evaluate() }
    private val tick = object : Runnable {
        override fun run() {
            safely("tick") {
                flush()
                noteSeen(force = false)
            }
            evaluate()
            main.postDelayed(this, TICK_MS)
        }
    }

    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (store.isGuardKey(key)) evaluateSoon(0)
    }
    private val rulesListener: () -> Unit = { evaluateSoon(0) }

    private val restoreDns = Runnable {
        val app = applicationContext
        Locker.run({ Locker.onPrivateDnsChanged(app) }) {}
    }
    private val dnsObserver = object : ContentObserver(main) {
        override fun onChange(selfChange: Boolean) {
            // Both settings change together; act once they have.
            main.removeCallbacks(restoreDns)
            main.postDelayed(restoreDns, 300)
        }
    }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SCREEN_OFF, Intent.ACTION_DREAMING_STARTED -> setInteractive(false)
                Intent.ACTION_USER_PRESENT -> setInteractive(true)
                Intent.ACTION_SCREEN_ON, Intent.ACTION_DREAMING_STOPPED -> setInteractive(usable())
            }
        }
    }

    private val packageReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            Apps.invalidate()
            evaluateSoon(0)
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        store = Store(this)
        usage = Usage.get(this)
        self = applicationInfo.loadLabel(packageManager).toString()
        noteConnected()

        store.register(prefsListener)
        RulesStore.addListener(rulesListener)
        for (key in listOf(SecureSettings.PRIVATE_DNS_MODE, SecureSettings.PRIVATE_DNS_SPECIFIER)) {
            contentResolver.registerContentObserver(Settings.Global.getUriFor(key), false, dnsObserver)
        }
        registerReceiver(screenReceiver, IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
            addAction(Intent.ACTION_DREAMING_STARTED)
            addAction(Intent.ACTION_DREAMING_STOPPED)
        }, RECEIVER_NOT_EXPORTED)
        registerReceiver(packageReceiver, IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addDataScheme("package")
        }, RECEIVER_NOT_EXPORTED)

        interactive = usable()
        tracker.setAccruing(interactive, elapsed())
        pipTracker.setAccruing(interactive, elapsed())
        running = true
        Notifier.cancelGuardOff(this)
        if (interactive) main.post(tick)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        if (!running) return
        when (event.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                // In case a screen broadcast went missing: windows are changing, so look again.
                if (!interactive && usable()) setInteractive(true)
                event.className?.let { classes[event.windowId] = it.toString() }
                stateTexts[event.windowId] = event.text.mapNotNull { it?.toString() }
                evaluateSoon(0)
            }
            AccessibilityEvent.TYPE_WINDOWS_CHANGED -> evaluateSoon(0)
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> {
                val pkg = event.packageName?.toString() ?: return
                val reads = pkg in DetectionRules.GUARD_PACKAGES || (pkg in DetectionRules.WATCHED && Inspector.enabled(this))
                if (reads) evaluateSoon(CONTENT_DELAY_MS)
            }
            else -> Unit
        }
    }

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: Intent?): Boolean {
        shutdown()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        shutdown()
        super.onDestroy()
    }

    private fun shutdown() {
        if (!running) return
        running = false
        safely("shutdown") {
            flush()
            noteSeen(force = true)
        }
        main.removeCallbacksAndMessages(null)
        store.unregister(prefsListener)
        RulesStore.removeListener(rulesListener)
        contentResolver.unregisterContentObserver(dnsObserver)
        runCatching { unregisterReceiver(screenReceiver) }
        runCatching { unregisterReceiver(packageReceiver) }
    }

    /** Several events in a row (or a burst of content changes) lead to one look. */
    private fun evaluateSoon(delayMs: Long) {
        if (delayMs == 0L) {
            main.removeCallbacks(soon)
            soonPending = true
            main.post(soon)
        } else if (!soonPending) {
            soonPending = true
            main.postDelayed(soon, delayMs)
        }
    }

    private fun setInteractive(on: Boolean) {
        if (!running || on == interactive) return
        interactive = on
        safely("screen") {
            record(tracker.setAccruing(on, elapsed()))
            record(pipTracker.setAccruing(on, elapsed()))
        }
        main.removeCallbacks(tick)
        main.removeCallbacks(recheck)
        if (on) main.post(tick) else noteSeen(force = true)
    }

    /**
     * One look at the screen. Settings guard first (a protected screen is
     * bounced), then the apps on screen (a blocked one gets the block
     * screen), then the bookkeeping for the app in front.
     */
    private fun evaluate() = safely("evaluate") { evaluateNow() }

    private fun evaluateNow() {
        main.removeCallbacks(recheck)
        if (!running || !interactive) return
        val wins = appWindows()
        forgetClosedWindows()
        val now = ZonedDateTime.now()
        val nowMs = elapsed()
        val locked = Locker.isLocked(this, store)
        val inspecting = Inspector.enabled(this)

        if (locked || inspecting) {
            var adminActive: Boolean? = null
            for (win in wins) {
                if (!inspecting && win.pkg !in DetectionRules.GUARD_PACKAGES) continue
                val snapshot = snapshot(win)
                val screen = if (locked && win.pkg in DetectionRules.GUARD_PACKAGES) {
                    val admin = adminActive ?: isAdminActive().also { adminActive = it }
                    ScreenMatcher.guarded(snapshot, self, admin)
                } else {
                    null
                }
                if (inspecting) Inspector.window(snapshot, self, screen?.let { "gesperrt: ${it.label}" })
                if (screen != null) {
                    bounce(screen)
                    return
                }
            }
        }

        val pip = wins.firstOrNull { it.window?.isInPictureInPictureMode == true }?.pkg
        if (pip != pipTracker.current) record(pipTracker.moveTo(pip, nowMs))
        val front = wins.firstOrNull { it.window?.isInPictureInPictureMode != true }?.pkg
        if (front == null) {
            // No app in front (a dream, a system screen): nothing accrues.
            record(tracker.moveTo(null, nowMs))
            return
        }
        val isNew = tracker.isNewOpen(front, nowMs)
        var next: ZonedDateTime? = null
        if (locked) {
            val rules = RulesStore.get(this)
            val targets = Apps.targets(this)
            val live = buildMap {
                tracker.current?.let { put(it, tracker.pending(nowMs)) }
                pipTracker.current?.let { put(it, (get(it) ?: 0) + pipTracker.pending(nowMs)) }
            }
            val counts = usage.snapshot(now, live)
            for (pkg in wins.map { it.pkg }.distinct()) {
                // Only the app in front can be a fresh open; split-screen partners are already open.
                val verdict = Engine.evaluate(rules, pkg, now, counts, targets, ongoing = pkg != front || !isNew)
                if (verdict.blocked) {
                    block(pkg, verdict, now, Engine.freeAt(rules, pkg, now, counts, targets))
                    return
                }
                next = earliest(next, verdict.recheckAt)
                if (pkg == front) next = earliest(next, warn(verdict.warnings, now))
            }
        }
        if (front != tracker.current) {
            record(tracker.moveTo(front, nowMs))
            if (isNew) usage.addLaunch(front, now)
        }
        next?.let { scheduleRecheck(it, now) }
    }

    /** The app windows on screen, the focused one first, then by layer (top first). */
    private fun appWindows(): List<Win> {
        val all = try {
            windows
        } catch (e: RuntimeException) {
            emptyList()
        }
        val apps = all.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
            .sortedWith(compareByDescending<AccessibilityWindowInfo> { it.isFocused || it.isActive }.thenByDescending { it.layer })
            .mapNotNull { w -> w.root?.let { root -> root.packageName?.let { Win(w, root, it.toString()) } } }
        if (apps.isNotEmpty() || all.isNotEmpty()) return apps
        // No window list (shouldn't happen with flagRetrieveInteractiveWindows): the active window will do.
        val root = rootInActiveWindow ?: return emptyList()
        return listOfNotNull(root.packageName?.let { Win(null, root, it.toString()) })
    }

    private fun forgetClosedWindows() {
        if (classes.size < 50 && stateTexts.size < 50) return
        val open = try {
            windows.map { it.id }.toSet()
        } catch (e: RuntimeException) {
            return
        }
        classes.keys.retainAll(open)
        stateTexts.keys.retainAll(open)
    }

    private fun snapshot(win: Win): WindowSnapshot {
        val ids = HashMap<String, MutableList<String>>()
        val texts = ArrayList<String>()
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(win.root)
        var seen = 0
        while (queue.isNotEmpty() && seen < MAX_NODES) {
            val node = queue.removeFirst()
            seen++
            val text = node.text?.toString()
            node.viewIdResourceName?.let { ids.getOrPut(it) { mutableListOf() }.add(text.orEmpty()) }
            if (!text.isNullOrBlank()) texts += text
            node.contentDescription?.toString()?.takeIf { it.isNotBlank() }?.let(texts::add)
            for (i in 0 until node.childCount) node.getChild(i)?.let(queue::add)
        }
        val id = win.window?.id
        val titles = (listOfNotNull(win.window?.title?.toString()) + id?.let(stateTexts::get).orEmpty()).filter { it.isNotBlank() }
        return WindowSnapshot(win.pkg, id?.let(classes::get), titles, ids, texts)
    }

    private fun isAdminActive() =
        getSystemService(DevicePolicyManager::class.java).isAdminActive(Locker.admin(this))

    /**
     * Back first (closes the dialog or page, so Settings doesn't reopen on
     * it and bounce again forever), then home.
     */
    private fun bounce(screen: Screen) {
        val nowMs = elapsed()
        if (nowMs - bouncedAt < BOUNCE_GAP_MS) {
            // Still there once the gap is over: bounce again then, events or not.
            main.postDelayed(recheck, BOUNCE_GAP_MS - (nowMs - bouncedAt) + 50)
            return
        }
        bouncedAt = nowMs
        performGlobalAction(GLOBAL_ACTION_BACK)
        main.postDelayed({ performGlobalAction(GLOBAL_ACTION_HOME) }, 150)
        if (nowMs - toastAt > TOAST_GAP_MS) {
            toastAt = nowMs
            Toast.makeText(this, R.string.guard_toast, Toast.LENGTH_SHORT).show()
        }
        if (Inspector.enabled(this)) Inspector.log("zurück + Startbildschirm: ${screen.label}")
    }

    private fun block(pkg: String, verdict: Verdict, now: ZonedDateTime, freeAt: ZonedDateTime?) {
        val nowMs = elapsed()
        // The block screen is on its way; the events in between change nothing. But if the app is
        // still (or again) in front once the gap is over, block again then, events or not.
        if (pkg == blockedPkg && nowMs - blockedAt < REBLOCK_GAP_MS) {
            main.postDelayed(recheck, REBLOCK_GAP_MS - (nowMs - blockedAt) + 50)
            return
        }
        val again = pkg == blockedPkg && nowMs - blockedAt < REPEAT_BLOCK_MS
        blockedPkg = pkg
        blockedAt = nowMs
        usage.addBlocked(pkg, now)
        val lines = BlockText.lines(this, verdict.blocks, now)
        val until = freeAt?.let { BlockText.at(this, it, now) }
        val shown = try {
            startActivity(BlockActivity.intent(this, pkg, Apps.label(this, pkg), lines, until))
            true
        } catch (e: RuntimeException) {
            false
        }
        // If the block screen didn't make it (or the app came straight back), home is the fallback.
        if (!shown || again) performGlobalAction(GLOBAL_ACTION_HOME)
        if (Inspector.enabled(this)) Inspector.log("gesperrt: $pkg — ${lines.joinToString(" | ")}")
    }

    /** Posts due warnings; returns when the next one is due. */
    private fun warn(warnings: List<Warning>, now: ZonedDateTime): ZonedDateTime? {
        var next: ZonedDateTime? = null
        for (w in warnings) {
            val key = "${w.scheduleId}@${Periods.start(w.period, w.runsOutAt).toEpochSecond()}"
            if (key in warned) continue
            val due = w.runsOutAt.minusMinutes(1)
            if (now.isBefore(due)) {
                next = earliest(next, due)
            } else {
                warned += key
                while (warned.size > 100) warned.remove(warned.first())
                Notifier.limitEndingSoon(this, w.scheduleId, w.name, BlockText.at(this, w.runsOutAt, now))
            }
        }
        return next
    }

    private fun scheduleRecheck(at: ZonedDateTime, now: ZonedDateTime) {
        val delay = Duration.between(now, at).toMillis().coerceIn(200, MAX_RECHECK_MS) + 50
        main.postDelayed(recheck, delay)
    }

    private fun record(accrued: UsageTracker.Accrued?) {
        accrued ?: return
        val to = Instant.now()
        usage.addTime(accrued.pkg, to.minusMillis(accrued.ms), to)
    }

    private fun flush() {
        record(tracker.take(elapsed()))
        record(pipTracker.take(elapsed()))
    }

    /**
     * Notes when the guard runs, to tell afterwards whether it was off: a
     * boot it never saw (Safe Mode starts no third-party service), or a
     * stretch in which Claustrum found it switched off.
     */
    private fun noteConnected() {
        val now = System.currentTimeMillis()
        val boot = Now.read(this).bootCount
        if (store.isConfigured) {
            val offSince = store.guardOffSince
            val lastBoot = store.guardBoot
            when {
                offSince != null -> store.guardGap = offSince..now
                lastBoot >= 0 && boot > lastBoot + 1 -> store.guardGap = (store.guardSeenAt ?: now)..now
            }
        }
        store.guardOffSince = null
        store.guardMissingAt = null
        store.guardBoot = boot
        store.guardSeenAt = now
        seenAt = elapsed()
    }

    private fun noteSeen(force: Boolean) {
        val nowMs = elapsed()
        if (!force && nowMs - seenAt < SEEN_EVERY_MS) return
        seenAt = nowMs
        store.guardSeenAt = System.currentTimeMillis()
    }

    private fun elapsed() = SystemClock.elapsedRealtime()

    /** Screen on and the keyguard gone. */
    private fun usable() = getSystemService(PowerManager::class.java).isInteractive &&
        !getSystemService(KeyguardManager::class.java).isKeyguardLocked

    /**
     * The guard must outlive anything one look can throw (a full disk, a
     * window gone mid-read): a crash would take it down until Android
     * rebinds it, with growing pauses.
     */
    private inline fun safely(what: String, block: () -> Unit) {
        try {
            block()
        } catch (e: RuntimeException) {
            Log.e("Claustrum", "guard: $what failed", e)
        }
    }

    private fun earliest(a: ZonedDateTime?, b: ZonedDateTime?) = when {
        a == null -> b
        b == null -> a
        b.isBefore(a) -> b
        else -> a
    }
}
