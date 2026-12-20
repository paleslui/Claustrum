package ch.novusopus.claustrum.ui

import android.app.Activity
import android.app.admin.DevicePolicyManager
import android.content.pm.PackageManager
import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import ch.novusopus.claustrum.Locker
import ch.novusopus.claustrum.R
import ch.novusopus.claustrum.Status
import ch.novusopus.claustrum.Store
import ch.novusopus.claustrum.ui.Ui.add
import java.text.DateFormat
import java.util.Date

/**
 * Status & setup after the first run: every item green or red, the current
 * Private DNS value against the expected one, and a red banner if the guard
 * is off or was off (Safe Mode, say). Fixing an item never needs the code.
 */
class HealthActivity : Activity() {
    private lateinit var info: TextView
    private lateinit var banner: TextView
    private lateinit var ack: Button
    private lateinit var rows: HealthRows

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val page = Ui.page(this, getString(R.string.health_title))
        banner = page.add(Ui.text(this, bold = true).apply { setTextColor(Ui.errorColor(context)) }, topDp = 12) as TextView
        ack = page.add(Ui.button(this, getString(R.string.banner_gap_ack), borderless = true) { acknowledgeGap() }, wrap = true) as Button
        info = page.add(Ui.text(this), topDp = 12) as TextView
        val checks = page.add(LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }, topDp = 8) as LinearLayout
        rows = HealthRows(this, checks)
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == HealthRows.NOTIFICATION_REQUEST) {
            rows.onPermissionResult(grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED)
            refresh()
        }
    }

    private fun refresh() {
        Locker.peek({ Locker.status(applicationContext) }) { result -> result.onSuccess(::render) }
    }

    private fun acknowledgeGap() {
        Locker.run({
            Store(applicationContext).guardGap = null
            Locker.status(applicationContext)
        }) { result -> result.onSuccess(::render) }
    }

    private fun render(s: Status) {
        val h = s.health
        val lines = buildList {
            if (!h.guardEnabled || !h.guardRunning) add(getString(R.string.banner_guard_off))
            h.gap?.let { add(getString(R.string.banner_gap, time(it.first), time(it.last))) }
            if (!s.dnsIntact && s.host != null) add(getString(R.string.banner_dns, Ui.host(this@HealthActivity, s.host)))
        }
        banner.text = lines.joinToString("\n")
        banner.visibility = Ui.visibleIf(lines.isNotEmpty())
        ack.visibility = Ui.visibleIf(h.gap != null)
        info.text = buildList {
            add(getString(if (s.deviceOwner) R.string.health_mode_owner else R.string.health_mode_guard))
            add(getString(if (h.guardRunning) R.string.health_running else R.string.health_not_running))
            add(getString(R.string.status_dns_now, dnsNow(s)))
            Ui.host(this@HealthActivity, s.host)?.let { add(getString(R.string.health_dns_expected, it)) }
        }.joinToString("\n")
        rows.render(h)
    }

    private fun dnsNow(s: Status): String = when (s.dnsMode) {
        DevicePolicyManager.PRIVATE_DNS_MODE_PROVIDER_HOSTNAME -> Ui.host(this, s.dnsHost) ?: getString(R.string.dns_mode_unknown)
        DevicePolicyManager.PRIVATE_DNS_MODE_OFF -> getString(R.string.dns_mode_off)
        DevicePolicyManager.PRIVATE_DNS_MODE_OPPORTUNISTIC -> getString(R.string.dns_mode_automatic)
        else -> getString(R.string.dns_mode_unknown)
    }

    private fun time(wallMs: Long) = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(wallMs))
}
