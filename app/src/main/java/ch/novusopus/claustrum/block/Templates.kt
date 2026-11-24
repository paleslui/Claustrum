package ch.novusopus.claustrum.block

import java.time.DayOfWeek

/**
 * Starting points for a new schedule. Each is an ordinary draft: the editor
 * opens with it filled in, and nothing is saved until "Speichern".
 * [installed] narrows the suggested apps to those on the phone.
 */
object Templates {
    enum class Kind { WORK, NIGHT, SOCIAL }

    val SOCIAL_APPS = setOf(
        "com.instagram.android", "com.instagram.barcelona", "com.zhiliaoapp.musically", "com.ss.android.ugc.trill",
        "com.facebook.katana", "com.facebook.lite", "com.snapchat.android", "com.twitter.android",
        "com.reddit.frontpage", "com.pinterest", "com.tumblr", "com.bereal.ft",
    )

    val SOCIAL_SITES = setOf(
        "instagram.com", "threads.net", "tiktok.com", "facebook.com", "snapchat.com", "x.com", "twitter.com",
        "reddit.com", "pinterest.com", "tumblr.com",
    )

    /** Alarm clocks stay usable at night. */
    val CLOCK_APPS = setOf("com.android.deskclock", "com.google.android.deskclock", "com.simplemobiletools.clock", "org.fossify.clock")

    fun schedule(kind: Kind, id: String, name: String, installed: Set<String>): Schedule = when (kind) {
        // Mo–Fr 08:00–17:00: social media blocked.
        Kind.WORK -> Schedule(
            id, name, "💼",
            apps = SOCIAL_APPS intersect installed,
            sites = SOCIAL_SITES,
            conditions = listOf(Condition.Time(DayOfWeek.entries.take(5).toSet(), listOf(TimeWindow(8 * 60, 17 * 60)))),
        )
        // Every night 22:00–06:00: everything but the alarm clock (and what's never blocked: phone, launcher, …).
        Kind.NIGHT -> Schedule(
            id, name, "🌙",
            mode = TargetMode.ALLOW_LISTED,
            apps = CLOCK_APPS intersect installed,
            conditions = listOf(Condition.Time(DayOfWeek.entries.toSet(), listOf(TimeWindow(22 * 60, 6 * 60)))),
        )
        // 10 minutes of social media per clock hour, apps and websites together.
        Kind.SOCIAL -> Schedule(
            id, name, "📵",
            apps = SOCIAL_APPS intersect installed,
            sites = SOCIAL_SITES,
            conditions = listOf(Condition.UsageLimit(10, Period.HOUR)),
        )
    }
}
