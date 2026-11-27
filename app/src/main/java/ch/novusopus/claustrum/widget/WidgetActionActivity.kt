package ch.novusopus.claustrum.widget

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import ch.novusopus.claustrum.Locker
import ch.novusopus.claustrum.MainActivity
import ch.novusopus.claustrum.R
import ch.novusopus.claustrum.guard.BlockText
import ch.novusopus.claustrum.guard.RulesStore
import java.time.Instant
import java.time.ZonedDateTime

/**
 * The widget's button, without a screen of its own: starts the Quick Block
 * (last apps, [Widgets.QUICK_HOURS]) or ends it. An activity rather than a
 * broadcast, because ending it may need the code, and then Claustrum opens.
 * Ending goes through Strict Mode's gate like everywhere else.
 */
class WidgetActionActivity : Activity() {

    companion object {
        const val ACTION_START = "ch.novusopus.claustrum.widget.START"
        const val ACTION_STOP = "ch.novusopus.claustrum.widget.STOP"

        fun intent(context: Context, action: String): Intent =
            Intent(context, WidgetActionActivity::class.java).setAction(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = applicationContext
        when (intent.action) {
            ACTION_START -> Locker.run({
                val nowMs = System.currentTimeMillis()
                val until = ZonedDateTime.now().plusHours(Widgets.QUICK_HOURS).toInstant().toEpochMilli()
                RulesStore.update(app) { rules ->
                    val q = rules.quickBlock
                    if (q == null || q.apps.isEmpty() || q.isActive(nowMs)) rules else rules.copy(quickBlock = q.copy(untilMs = until))
                }
                RulesStore.get(app).quickBlock?.takeIf { it.isActive(nowMs) }?.untilMs
            }) { result ->
                result.getOrNull()?.let { until ->
                    val now = ZonedDateTime.now()
                    toast(getString(R.string.widget_quick_started, BlockText.at(this, Instant.ofEpochMilli(until).atZone(now.zone), now)))
                }
                done()
            }
            ACTION_STOP -> Locker.run({
                RulesStore.update(app) { rules ->
                    rules.copy(quickBlock = rules.quickBlock?.copy(untilMs = System.currentTimeMillis()))
                }
            }) { result ->
                when (result.getOrNull()) {
                    RulesStore.Result.Saved -> toast(getString(R.string.widget_quick_stopped))
                    is RulesStore.Result.NeedsCode, RulesStore.Result.Unreadable -> {
                        toast(getString(R.string.widget_quick_needs_code))
                        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }
                    null -> toast(getString(R.string.unexpected_error))
                }
                done()
            }
            else -> done()
        }
    }

    private fun toast(text: String) = Toast.makeText(applicationContext, text, Toast.LENGTH_SHORT).show()

    private fun done() {
        Widgets.update(this, force = true)
        finish()
    }
}
