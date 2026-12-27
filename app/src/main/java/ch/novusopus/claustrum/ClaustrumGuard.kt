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
import ch.novusopus.claustrum.guard.TestBuild
import ch.novusopus.claustrum.block.Engine
import ch.novusopus.claustrum.block.Periods
import ch.novusopus.claustrum.block.Rules
import ch.novusopus.claustrum.block.Sites
import ch.novusopus.claustrum.block.StrictExtras
import ch.novusopus.claustrum.block.Subject
import ch.novusopus.claustrum.block.UsageTracker
import ch.novusopus.claustrum.block.Verdict
import ch.novusopus.claustrum.block.Warning
import ch.novusopus.claustrum.guard.Apps
import ch.novusopus.claustrum.guard.BlockText
import ch.novusopus.claustrum.guard.BrowserRule
import ch.novusopus.claustrum.guard.DetectionRules
import ch.novusopus.claustrum.guard.Health
import ch.novusopus.claustrum.guard.Inspector
import ch.novusopus.claustrum.guard.Notifier
import ch.novusopus.claustrum.guard.Precondition
import ch.novusopus.claustrum.guard.RulesStore
import ch.novusopus.claustrum.guard.Screen
import ch.novusopus.claustrum.guard.ScreenMatcher
import ch.novusopus.claustrum.guard.SecureSettings
import ch.novusopus.claustrum.guard.Signals
import ch.novusopus.claustrum.guard.Usage
import ch.novusopus.claustrum.guard.WindowSnapshot
import ch.novusopus.claustrum.widget.Widgets
import java.time.Duration
import java.time.Instant
import java.time.ZonedDateTime

/**
 * The guard: Claustrum's one accessibility service. It
 *  - sees which app is in front, counts its time (screen on only) and its
 *    opens, and in the supported browsers the time and opens of the sites a
 *    schedule names (read from the address bar),
 *  - while locked, blocks apps, websites and keyword pages that a schedule
 *    or the Quick Block blocks (block screen) and bounces protected screens
 *    to the home screen (Settings pages, and with Strict Mode's extras the
 *    install and uninstall prompts, Recents, all of Settings),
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
        /** Browsers change their contents all the time; the address bar needs a look only now and then. */
        private const val BROWSER_DELAY_MS = 500L
        /** Recents is told apart from the home screen by its buttons; if that ever goes wrong, stop bouncing for a while. */
        private const val LOOP_PAUSE_MS = 30_000L
        private const val LOOP_BOUNCES = 3
        private const val MAX_TITLE_NODES = 150
        private const val MAX_BAR_NODES = 200
        /** A browser just come to the front may not have laid out its address bar yet. */
        private const val BAR_GRACE_MS = 2_000L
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

    /**
     * What a browser's address bar (and, for keywords, the page title)
     * showed. [unreadable]: no address bar on screen and none read since
     * this browser came to the front.
     */
    private data class Page(val url: String?, val host: String?, val title: String?, val unreadable: Boolean = false)

    private val main = Handler(Looper.getMainLooper())
    private val tracker = UsageTracker()
    // A picture-in-picture window accrues time on its own (it can't be covered by the block screen, but it counts).
    private val pipTracker = UsageTracker()
    // The counted site shown in the browser in front, alongside the browser's own time.
    private val siteTracker = UsageTracker()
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
    private var lastPage: Page? = null
    private var lastPagePkg: String? = null
    private var pageFrontSince = 0L
    /** View IDs of address bars found by their name under another package's prefix (some forks), per browser. */
    private val barIds = HashMap<String, String>()
    private var recentsStuck = 0
    private var recentsClearSinceBounce = true
    private var recentsPausedUntil = Long.MIN_VALUE / 2

    // Derived from the rules, refreshed whenever they change.
    private var guardPackages: Set<String> = emptySet()
    private var countsSites = false
    private var watchesPages = false

    private val soon = Runnable { soonPending = false; evaluate() }
    private val recheck = Runnable { evaluate() }
    private val tick = object : Runnable {
        override fun run() {
            safely("tick") {
                flush()
                noteSeen(force = false)
                // A permission granted (or location switched on) since the last look.
                Signals.refresh(this@ClaustrumGuard)
            }
            evaluate()
            // Today's limits on the home screen follow the counting.
            safely("widgets") { Widgets.update(this@ClaustrumGuard) }
            main.postDelayed(this, TICK_MS)
        }
    }

    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (store.isGuardKey(key)) evaluateSoon(0)
    }
    private val rulesListener: () -> Unit = {
        safely("rules") { readRules() }
        evaluateSoon(0)
    }
    private val signalsListener: () -> Unit = { evaluateSoon(0) }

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
        if (TestBuild.refusedHere(this)) {
            refused = true
            disableSelf()
            return
        }
        store = Store(this)
        usage = Usage.get(this)
        self = applicationInfo.loadLabel(packageManager).toString()
        noteConnected()

        store.register(prefsListener)
        RulesStore.addListener(rulesListener)
        readRules()
        Signals.addListener(signalsListener)
        Signals.attach(this)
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
        siteTracker.setAccruing(interactive, elapsed())
        running = true
        Notifier.cancelGuardOff(this)
        if (interactive) main.post(tick)
    }

    /** The debug build on a real phone: does nothing at all (TestBuild). */
    private var refused = false

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        if (refused) return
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
                when {
                    pkg in guardPackages -> evaluateSoon(CONTENT_DELAY_MS)
                    pkg in DetectionRules.BROWSER_PACKAGES && (countsSites || watchesPages) -> evaluateSoon(BROWSER_DELAY_MS)
                    pkg in DetectionRules.WATCHED && Inspector.enabled(this) -> evaluateSoon(CONTENT_DELAY_MS)
                }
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
        Signals.removeListener(signalsListener)
        Signals.detach()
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
            record(siteTracker.setAccruing(on, elapsed()))
        }
        main.removeCallbacks(tick)
        main.removeCallbacks(recheck)
        if (on) main.post(tick) else noteSeen(force = true)
    }

    /** What the rules say about reading windows, worked out once per change instead of on every look. */
    private fun readRules() {
        val rules = RulesStore.get(this)
        val extras = rules.activeExtras
        guardPackages = DetectionRules.guardPackages { extraOn(extras, it) }
        countsSites = rules.countedSites.isNotEmpty()
        watchesPages = rules.watchesPages
    }

    private fun extraOn(extras: StrictExtras, p: Precondition) = when (p) {
        Precondition.NO_INSTALL -> extras.noInstall
        Precondition.NO_UNINSTALL -> extras.noUninstall
        Precondition.NO_RECENTS -> extras.noRecents
        Precondition.NO_SETTINGS -> extras.noSettings
        else -> false
    }

    /** The state guarded screens depend on, each asked of Android at most once per look and only if needed. */
    private inner class Preconditions(private val extras: StrictExtras) {
        private val admin by lazy { isAdminActive() }
        private val listener by lazy { Health.listenerEnabled(this@ClaustrumGuard) }
        private val location by lazy { Signals.hasBackgroundLocation(this@ClaustrumGuard) }

        fun holds(p: Precondition): Boolean = when (p) {
            Precondition.ALWAYS -> true
            Precondition.ADMIN_ACTIVE -> admin
            Precondition.LISTENER_ENABLED -> listener
            Precondition.LOCATION_GRANTED -> location
            else -> extraOn(extras, p)
        }
    }

    /**
     * One look at the screen. Protected screens first (bounced), then the
     * apps on screen and the page in the browser in front (a blocked one
     * gets the block screen), then the bookkeeping for what's in front.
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
        if (inspecting) Inspector.beginLook()
        val rules = RulesStore.get(this)

        var sawRecents = false
        if (locked || inspecting) {
            var preconditions: Preconditions? = null
            for (win in wins) {
                val watched = win.pkg in guardPackages
                val guarded = locked && watched
                if (!inspecting && !guarded) continue
                val snapshot = snapshot(win)
                // Unlocked, for the Inspector: what the guard would do once locked.
                val match = if (watched) {
                    val p = preconditions ?: Preconditions(rules.activeExtras).also { preconditions = it }
                    ScreenMatcher.guarded(snapshot, self) { p.holds(it) }
                } else {
                    null
                }
                // Not Claustrum's own screens: the Inspector's would show up every time its list is read.
                if (inspecting && win.pkg != packageName) Inspector.window(snapshot, self, match?.let { "wäre gesperrt: ${it.label}" })
                val screen = match.takeIf { guarded }
                if (screen == Screen.RECENTS) sawRecents = true
                if (screen != null && bounce(screen)) return
            }
        }
        if (!sawRecents) recentsClearSinceBounce = true

        val pip = wins.firstOrNull { it.window?.isInPictureInPictureMode == true }?.pkg
        if (pip != pipTracker.current) record(pipTracker.moveTo(pip, nowMs))
        val frontWin = wins.firstOrNull { it.window?.isInPictureInPictureMode != true }
        val front = frontWin?.pkg
        if (frontWin == null || front == null) {
            // No app in front (a dream, a system screen): nothing accrues.
            record(tracker.moveTo(null, nowMs))
            record(siteTracker.moveTo(null, nowMs))
            return
        }

        val page = page(frontWin, rules, locked, inspecting, nowMs)
        val siteKey = page?.host?.let { Sites.mostSpecific(rules.countedSites, it) }?.let(Sites::key)
        val isNew = tracker.isNewOpen(front, nowMs)
        val siteIsNew = siteKey != null && siteTracker.isNewOpen(siteKey, nowMs)
        var next: ZonedDateTime? = null
        if (locked) {
            // A supported browser that shows no address at all is, for this look, one Claustrum can't read.
            val targets = Apps.targets(this).let { if (page?.unreadable == true) it.withUnsupported(front) else it }
            val live = HashMap<String, Long>()
            for (t in listOf(tracker, pipTracker, siteTracker)) t.current?.let { live.merge(it, t.pending(nowMs), Long::plus) }
            val counts = usage.snapshot(now, live)
            val env = Signals.current()
            for (pkg in wins.map { it.pkg }.distinct()) {
                // Only the app in front can be a fresh open; split-screen partners are already open.
                val verdict = Engine.evaluate(rules, pkg, now, counts, targets, ongoing = pkg != front || !isNew, env)
                if (verdict.blocked) {
                    val label = Apps.label(this, pkg)
                    block(pkg, pkg, label, verdict, now, Engine.freeAt(rules, pkg, now, counts, targets, env), countAs = pkg, back = false)
                    return
                }
                next = earliest(next, verdict.recheckAt)
                if (pkg == front) next = earliest(next, warn(verdict.warnings, now))
            }
            if (page != null && rules.watchesPages) {
                val subject = Subject.Page(page.host, listOfNotNull(page.url, page.title))
                val verdict = Engine.evaluate(rules, subject, now, counts, targets, ongoing = siteKey != null && !siteIsNew, env)
                if (verdict.blocked) {
                    blockPage(front, page, siteKey, rules, verdict, now, Engine.freeAt(rules, subject, now, counts, targets, env), back = true)
                    return
                }
                next = earliest(next, verdict.recheckAt)
                next = earliest(next, warn(verdict.warnings, now))
            }
            // A browser in the other half of a split screen: its page counts too (no Back: that would go to the focused half).
            // In picture-in-picture nothing can cover it; see README › Limits.
            if (rules.watchesPages) {
                for (win in wins) {
                    if (win === frontWin || win.window?.isInPictureInPictureMode == true) continue
                    val browser = DetectionRules.browser(win.pkg) ?: continue
                    val other = readPage(win, browser, wantTitle = rules.schedules.any { it.enabled && it.keywords.isNotEmpty() }) ?: continue
                    val subject = Subject.Page(other.host, listOfNotNull(other.url, other.title))
                    val verdict = Engine.evaluate(rules, subject, now, counts, targets, ongoing = true, env)
                    if (verdict.blocked) {
                        val key = other.host?.let { Sites.mostSpecific(rules.countedSites, it) }?.let(Sites::key)
                        blockPage(win.pkg, other, key, rules, verdict, now, Engine.freeAt(rules, subject, now, counts, targets, env), back = false)
                        return
                    }
                }
            }
        }
        if (front != tracker.current) {
            record(tracker.moveTo(front, nowMs))
            if (isNew) usage.addLaunch(front, now)
        }
        if (siteKey != siteTracker.current) {
            record(siteTracker.moveTo(siteKey, nowMs))
            if (siteIsNew && siteKey != null) usage.addLaunch(siteKey, now)
        }
        next?.let { scheduleRecheck(it, now) }
    }

    /**
     * The page in [win] if it's a supported browser and something needs it:
     * counted sites (also unlocked), websites and keywords (locked), the
     * Inspector. If the address bar isn't there (scrolled away with the
     * page, a video in full screen), the last address read stands for as
     * long as this browser stays in front. If none was read since it came
     * to the front (a page saved to the home screen, a browser screen
     * without a bar), the page is [Page.unreadable]: keywords still see its
     * title, and a schedule blocking unsupported browsers blocks it.
     */
    private fun page(win: Win, rules: Rules, locked: Boolean, inspecting: Boolean, nowMs: Long): Page? {
        val browser = DetectionRules.browser(win.pkg)
        if (browser == null) {
            lastPage = null
            lastPagePkg = null
            return null
        }
        if (!(countsSites || (locked && watchesPages) || inspecting)) return null
        if (lastPagePkg != win.pkg) {
            lastPage = null
            lastPagePkg = win.pkg
            pageFrontSince = nowMs
        }
        val wantTitle = inspecting || (locked && rules.schedules.any { it.enabled && it.keywords.isNotEmpty() })
        val read = readPage(win, browser, wantTitle)
        if (read != null) {
            lastPage = read
            lastPagePkg = win.pkg
            if (inspecting) Inspector.changed("${browser.name}: Adresse=${read.url} host=${read.host} Titel=${read.title}")
            return read
        }
        lastPage?.let { return it }
        if (inspecting) Inspector.changed("${browser.name}: keine Adressleiste")
        val settling = nowMs - pageFrontSince < BAR_GRACE_MS
        // Look again once the grace is over, whether or not the page changes meanwhile.
        if (settling) evaluateSoon(BAR_GRACE_MS - (nowMs - pageFrontSince) + 50)
        return Page(null, null, if (wantTitle) webTitle(win.root) else null, unreadable = !settling)
    }

    /**
     * Reads just the address bar (one lookup by view ID) and, if asked, the
     * title of the web content. Null: no address bar on screen. A fork whose
     * view IDs carry another package's name is found once by walking the
     * tree, and looked up directly from then on.
     */
    private fun readPage(win: Win, browser: BrowserRule, wantTitle: Boolean): Page? {
        val bar = findBar(win, browser) ?: return null
        val url = if (bar.isShowingHintText) null else bar.text?.toString()?.takeIf { it.isNotBlank() }
        return Page(url, url?.let(Sites::hostOf), if (wantTitle) webTitle(win.root) else null)
    }

    private fun findBar(win: Win, browser: BrowserRule): AccessibilityNodeInfo? {
        val candidates = listOfNotNull(barIds[win.pkg]) + browser.urlBarIds.map { if (it.startsWith(":")) win.pkg + it else it }
        for (full in candidates.distinct()) {
            val found = try {
                win.root.findAccessibilityNodeInfosByViewId(full).firstOrNull()
            } catch (e: RuntimeException) {
                null
            }
            if (found != null) return found
        }
        val suffixes = browser.urlBarIds.map { it.substring(it.indexOf(":id/")) }
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(win.root)
        var seen = 0
        while (queue.isNotEmpty() && seen < MAX_BAR_NODES) {
            val node = queue.removeFirst()
            seen++
            val id = node.viewIdResourceName
            if (id != null && suffixes.any { id.endsWith(it) }) {
                barIds[win.pkg] = id
                return node
            }
            for (i in 0 until node.childCount) node.getChild(i)?.let(queue::add)
        }
        return null
    }

    /** The title of the web content: the text of its WebView node (Chromium and GeckoView both expose it there). */
    private fun webTitle(root: AccessibilityNodeInfo): String? {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var seen = 0
        while (queue.isNotEmpty() && seen < MAX_TITLE_NODES) {
            val node = queue.removeFirst()
            seen++
            if (node.className?.toString()?.endsWith("WebView") == true) {
                (node.text ?: node.contentDescription)?.toString()?.takeIf { it.isNotBlank() }?.let { return it }
            }
            for (i in 0 until node.childCount) node.getChild(i)?.let(queue::add)
        }
        return null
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
            if (node.isVisibleToUser) node.viewIdResourceName?.let { ids.getOrPut(it) { mutableListOf() }.add(text.orEmpty()) }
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
     * it and bounce again forever), then home. False: not bounced (Recents
     * paused after bouncing in a loop), go on looking.
     */
    private fun bounce(screen: Screen): Boolean {
        val nowMs = elapsed()
        if (screen == Screen.RECENTS && nowMs < recentsPausedUntil) return false
        if (nowMs - bouncedAt < BOUNCE_GAP_MS) {
            // Still there once the gap is over: bounce again then, events or not.
            main.postDelayed(recheck, BOUNCE_GAP_MS - (nowMs - bouncedAt) + 50)
            return true
        }
        if (screen == Screen.RECENTS && recentsLooping(nowMs)) return false
        bouncedAt = nowMs
        performGlobalAction(GLOBAL_ACTION_BACK)
        main.postDelayed({ performGlobalAction(GLOBAL_ACTION_HOME) }, 150)
        if (nowMs - toastAt > TOAST_GAP_MS) {
            toastAt = nowMs
            Toast.makeText(this, R.string.guard_toast, Toast.LENGTH_SHORT).show()
        }
        return true
    }

    /**
     * Recents is recognised by buttons only it shows. Should the home screen
     * ever look like it on some launcher, bouncing would never end. A loop is
     * Recents still matching after a bounce without any look in between that
     * didn't match: after [LOOP_BOUNCES] of those, it pauses for
     * [LOOP_PAUSE_MS]. Opening Recents again and again doesn't count (the
     * home screen in between is a clear look). Only for Recents; the
     * protected Settings pages never pause.
     */
    private fun recentsLooping(nowMs: Long): Boolean {
        recentsStuck = if (recentsClearSinceBounce) 0 else recentsStuck + 1
        recentsClearSinceBounce = false
        if (recentsStuck < LOOP_BOUNCES) return false
        recentsStuck = 0
        recentsPausedUntil = nowMs + LOOP_PAUSE_MS
        return true
    }

    /**
     * The block screen for [key] (an app, or a page), showing [iconPkg]'s
     * icon and "[label] ist gesperrt". [back]: go back first, so the
     * browser leaves the blocked page behind it.
     */
    private fun block(
        key: String,
        iconPkg: String,
        label: String,
        verdict: Verdict,
        now: ZonedDateTime,
        freeAt: ZonedDateTime?,
        countAs: String,
        back: Boolean,
    ) {
        val nowMs = elapsed()
        // The block screen is on its way; the events in between change nothing. But if it's
        // still (or again) in front once the gap is over, block again then, events or not.
        if (key == blockedPkg && nowMs - blockedAt < REBLOCK_GAP_MS) {
            main.postDelayed(recheck, REBLOCK_GAP_MS - (nowMs - blockedAt) + 50)
            return
        }
        val again = key == blockedPkg && nowMs - blockedAt < REPEAT_BLOCK_MS
        blockedPkg = key
        blockedAt = nowMs
        usage.addBlocked(countAs, now)
        val lines = BlockText.lines(this, verdict.blocks, now)
        val until = freeAt?.let { BlockText.at(this, it, now) }
        val intent = BlockActivity.intent(this, iconPkg, label, lines, until)
        val show = Runnable {
            val shown = try {
                startActivity(intent)
                true
            } catch (e: RuntimeException) {
                false
            }
            // If the block screen didn't make it (or it came straight back), home is the fallback.
            if (!shown || again) performGlobalAction(GLOBAL_ACTION_HOME)
        }
        if (back) {
            performGlobalAction(GLOBAL_ACTION_BACK)
            main.postDelayed(show, 120)
        } else {
            show.run()
        }
    }

    /** A blocked page: counted under its site, or the keyword that caught it. */
    private fun blockPage(
        browser: String,
        page: Page,
        siteKey: String?,
        rules: Rules,
        verdict: Verdict,
        now: ZonedDateTime,
        freeAt: ZonedDateTime?,
        back: Boolean,
    ) {
        val texts = listOfNotNull(page.url, page.title)
        val keyword = Sites.keywordHit(rules.schedules.filter { it.enabled }.flatMap { it.keywords }, texts)
        val countAs = siteKey ?: keyword?.let { Sites.KEYWORD_PREFIX + it } ?: browser
        val label = page.host?.takeIf { siteKey != null || keyword == null } ?: getString(R.string.block_this_page)
        block("page:${page.host ?: keyword}", browser, label, verdict, now, freeAt, countAs, back)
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
        record(siteTracker.take(elapsed()))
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
