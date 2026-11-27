package ch.novusopus.claustrum.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.util.Log
import android.widget.RemoteViews
import ch.novusopus.claustrum.R
import ch.novusopus.claustrum.block.Condition
import ch.novusopus.claustrum.block.Engine
import ch.novusopus.claustrum.block.Rules
import ch.novusopus.claustrum.guard.Apps
import ch.novusopus.claustrum.guard.BlockText
import ch.novusopus.claustrum.guard.Usage
import ch.novusopus.claustrum.guard.RulesStore
import ch.novusopus.claustrum.ui.QuickBlockActivity
import ch.novusopus.claustrum.ui.SchedulesActivity
import ch.novusopus.claustrum.ui.Texts
import java.time.Instant
import java.time.ZonedDateTime

/**
 * The two home-screen widgets: Quick Block (start for an hour with the last
 * apps, or end) and today's limits. Updated when the rules change and, while
 * the screen is on, with the guard's tick; pushed only when the text changed.
 */
object Widgets {
    const val QUICK_HOURS = 1L

    @Volatile private var lastQuick: String? = null
    @Volatile private var lastLimits: String? = null

    fun update(context: Context, force: Boolean = false) {
        val app = context.applicationContext
        val manager = AppWidgetManager.getInstance(app) ?: return
        val quickIds = manager.getAppWidgetIds(ComponentName(app, QuickWidget::class.java))
        val limitIds = manager.getAppWidgetIds(ComponentName(app, LimitsWidget::class.java))
        if (quickIds.isEmpty() && limitIds.isEmpty()) return
        val rules = RulesStore.get(app)
        val now = ZonedDateTime.now()
        if (quickIds.isNotEmpty()) {
            val (state, action) = quickState(app, rules, now)
            val key = "$state|$action"
            if (force || key != lastQuick) {
                lastQuick = key
                manager.updateAppWidget(quickIds, quickViews(app, rules, state, action))
            }
        }
        if (limitIds.isNotEmpty()) {
            val text = limitsText(app, rules, now)
            if (force || text != lastLimits) {
                lastLimits = text
                manager.updateAppWidget(limitIds, limitsViews(app, text))
            }
        }
    }

    /** [update], forced, for callers outside the guard: the process also runs the guard and must not crash. */
    fun safeUpdate(context: Context) {
        try {
            update(context, force = true)
        } catch (e: RuntimeException) {
            Log.e("Claustrum", "widgets", e)
        }
    }

    private enum class QuickAction { START, STOP, SETUP }

    private fun quickState(context: Context, rules: Rules, now: ZonedDateTime): Pair<String, QuickAction> {
        val q = rules.quickBlock
        val nowMs = now.toInstant().toEpochMilli()
        return when {
            q != null && q.isActive(nowMs) -> {
                val state = q.untilMs?.let { context.getString(R.string.widget_quick_until, BlockText.at(context, Instant.ofEpochMilli(it).atZone(now.zone), now)) }
                    ?: context.getString(R.string.widget_quick_forever)
                state to QuickAction.STOP
            }
            q != null && q.apps.isNotEmpty() -> context.getString(R.string.widget_quick_off) to QuickAction.START
            else -> context.getString(R.string.widget_quick_off) to QuickAction.SETUP
        }
    }

    private fun quickViews(context: Context, rules: Rules, state: String, action: QuickAction): RemoteViews {
        val views = RemoteViews(context.packageName, R.layout.widget_quick)
        views.setTextViewText(R.id.widgetQuickState, state)
        views.setTextViewText(
            R.id.widgetQuickButton,
            context.getString(
                when (action) {
                    QuickAction.START -> R.string.widget_quick_start
                    QuickAction.STOP -> R.string.widget_quick_stop
                    QuickAction.SETUP -> R.string.widget_quick_setup
                }
            ),
        )
        val intent = when (action) {
            QuickAction.START -> WidgetActionActivity.intent(context, WidgetActionActivity.ACTION_START)
            QuickAction.STOP -> WidgetActionActivity.intent(context, WidgetActionActivity.ACTION_STOP)
            QuickAction.SETUP -> Intent(context, QuickBlockActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        views.setOnClickPendingIntent(
            R.id.widgetQuickButton,
            PendingIntent.getActivity(context, action.ordinal, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT),
        )
        views.setOnClickPendingIntent(
            R.id.widgetRoot,
            PendingIntent.getActivity(
                context, 10, Intent(context, QuickBlockActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            ),
        )
        return views
    }

    /** One line per schedule with limits: what's left, or used up. */
    private fun limitsText(context: Context, rules: Rules, now: ZonedDateTime): String {
        val usage = Usage.get(context).snapshot(now)
        val targets = Apps.targets(context)
        val lines = rules.schedules.filter { it.enabled }.mapNotNull { s ->
            val parts = s.conditions.mapNotNull { c ->
                when (c) {
                    is Condition.UsageLimit -> {
                        val leftMs = c.minutes * 60_000L - Engine.used(s, c, usage, targets)
                        val period = Texts.period(context, c.period)
                        if (leftMs <= 0) {
                            context.getString(R.string.widget_limit_used_up, period)
                        } else {
                            context.getString(R.string.widget_limit_time_left, Texts.minutes(((leftMs + 59_999) / 60_000).toInt()), period)
                        }
                    }
                    is Condition.LaunchLimit -> context.getString(
                        R.string.widget_limit_opens,
                        Engine.used(s, c, usage, targets).toInt().coerceAtMost(c.count), c.count, Texts.period(context, c.period),
                    )
                    else -> null
                }
            }
            if (parts.isEmpty()) null else "${s.icon} ${s.name}".trim() + ": " + parts.joinToString(" · ")
        }
        return lines.joinToString("\n").ifEmpty { context.getString(R.string.widget_limits_none) }
    }

    private fun limitsViews(context: Context, text: String): RemoteViews {
        val views = RemoteViews(context.packageName, R.layout.widget_limits)
        views.setTextViewText(R.id.widgetLimits, text)
        views.setOnClickPendingIntent(
            R.id.widgetRoot,
            PendingIntent.getActivity(
                context, 11, Intent(context, SchedulesActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            ),
        )
        return views
    }
}

/** Quick Block on the home screen. */
class QuickWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = Widgets.safeUpdate(context)
}

/** Today's limits on the home screen. */
class LimitsWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = Widgets.safeUpdate(context)
}
