package ch.novusopus.claustrum.guard

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.AtomicFile
import android.util.Log
import ch.novusopus.claustrum.Locker
import ch.novusopus.claustrum.block.Loosening
import ch.novusopus.claustrum.block.Rules
import ch.novusopus.claustrum.block.RulesJson
import ch.novusopus.claustrum.block.Strictness
import ch.novusopus.claustrum.widget.Widgets
import java.io.File
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The blocking rules, in app-private storage, and Strict Mode's gate: every
 * change goes through [update], which refuses loosening while locked.
 * Kept in memory once read; listeners (the guard, open screens) hear of
 * each change on the main thread.
 */
object RulesStore {
    private const val TAG = "Claustrum"
    private const val FILE = "rules.json"

    private val lock = Any()
    @Volatile private var cached: Rules? = null
    /** The stored file couldn't be read; until a save while unlocked, nothing may overwrite it. */
    @Volatile private var unreadable = false
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    private val main = Handler(Looper.getMainLooper())

    sealed interface Result {
        data object Saved : Result
        /** Loosening while locked in Strict Mode: needs the code (an unlock) first. */
        data class NeedsCode(val loosenings: List<Loosening>) : Result
        /** The stored rules couldn't be read. While locked nothing is saved over them; unlock first. */
        data object Unreadable : Result
    }

    fun get(context: Context): Rules = cached ?: synchronized(lock) {
        cached ?: read(context).also { cached = it }
    }

    /**
     * Applies [change]. While locked with Strict Mode on, only if the result
     * is at least as strict as before ([Strictness]); otherwise nothing changes.
     */
    fun update(context: Context, change: (Rules) -> Rules): Result {
        val result = synchronized(lock) {
            val before = get(context)
            val after = change(before)
            if (after == before) return Result.Saved
            // Fail closed: whatever the file held may have been stricter than "nothing".
            if (unreadable && Locker.isLocked(context)) return Result.Unreadable
            if (before.strict && Locker.isLocked(context)) {
                val loosenings = Strictness.loosenings(before, after, System.currentTimeMillis(), Apps.launchable(context))
                if (loosenings.isNotEmpty()) return Result.NeedsCode(loosenings)
            }
            write(context, after)
            Result.Saved
        }
        notifyListeners(context)
        return result
    }

    /** Without the gate: setup (before anything is locked) and Remove. */
    fun replace(context: Context, rules: Rules) {
        synchronized(lock) { write(context, rules) }
        notifyListeners(context)
    }

    fun clear(context: Context) {
        synchronized(lock) {
            file(context).delete()
            cached = Rules()
            unreadable = false
        }
        notifyListeners(context)
    }

    fun addListener(listener: () -> Unit) = listeners.add(listener)

    fun removeListener(listener: () -> Unit) = listeners.remove(listener)

    private fun notifyListeners(context: Context) = main.post {
        listeners.forEach { it() }
        // On the main thread of the process that also runs the guard: a widget must never take it down.
        try {
            Widgets.update(context)
        } catch (e: RuntimeException) {
            Log.e(TAG, "widgets", e)
        }
    }

    private fun file(context: Context) = AtomicFile(File(context.filesDir, FILE))

    private fun read(context: Context): Rules {
        val file = file(context)
        if (!file.baseFile.exists()) return Rules()
        return try {
            RulesJson.read(String(file.readFully(), Charsets.UTF_8))
        } catch (e: Exception) {
            // AtomicFile rules out half-written files, so this would be a bug. Keep a copy for a look.
            Log.e(TAG, "rules unreadable", e)
            unreadable = true
            runCatching { file.baseFile.copyTo(File(context.filesDir, "$FILE.unreadable"), overwrite = true) }
            Rules()
        }
    }

    private fun write(context: Context, rules: Rules) {
        val file = file(context)
        val out = file.startWrite()
        try {
            out.write(RulesJson.write(rules).toByteArray(Charsets.UTF_8))
            file.finishWrite(out)
            cached = rules
            unreadable = false
        } catch (e: IOException) {
            file.failWrite(out)
            throw e
        }
    }
}
