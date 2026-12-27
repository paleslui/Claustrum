package ch.novusopus.claustrum.guard

import android.content.Context
import android.os.Build
import ch.novusopus.claustrum.R

/**
 * The debug build is a separate, debuggable app. A debuggable app that holds
 * accessibility access could be taken over through USB debugging (a debugger
 * attached to it runs with its rights), so it must never guard a real phone:
 * on anything but an emulator it switches its services off and only offers
 * to uninstall itself. The release build is never affected (R.bool.emulator_only
 * is false there).
 */
object TestBuild {
    fun refusedHere(context: Context): Boolean =
        context.resources.getBoolean(R.bool.emulator_only) && !isEmulator()

    private fun isEmulator(): Boolean =
        Build.HARDWARE == "ranchu" || Build.HARDWARE == "goldfish" ||
            Build.PRODUCT.startsWith("sdk_") || Build.FINGERPRINT.startsWith("generic")
}
