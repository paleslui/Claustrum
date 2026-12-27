package ch.novusopus.claustrum.ui

import android.app.Activity
import android.app.admin.DevicePolicyManager
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import ch.novusopus.claustrum.Locker
import ch.novusopus.claustrum.R
import ch.novusopus.claustrum.ui.Ui.add

/**
 * What the debug build shows on a real phone instead of Claustrum (TestBuild):
 * an explanation and the way out. A screen of its own, so none of the home
 * screen's machinery starts. Gives up device admin first, so uninstalling
 * needs no code.
 */
class TestBuildActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val dpm = getSystemService(DevicePolicyManager::class.java)
        val admin = Locker.admin(this)
        if (dpm.isAdminActive(admin)) dpm.removeActiveAdmin(admin)
        val page = Ui.page(this, getString(R.string.test_build_title))
        page.add(Ui.text(this, getString(R.string.test_build_text)), topDp = 12)
        page.add(Ui.button(this, getString(R.string.uninstall)) {
            startActivity(Intent(Intent.ACTION_DELETE, Uri.fromParts("package", packageName, null)))
        }, topDp = 24)
    }
}
