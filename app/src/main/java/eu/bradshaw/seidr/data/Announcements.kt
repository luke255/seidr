package eu.bradshaw.seidr.data

import android.content.Context
import androidx.annotation.StringRes
import androidx.core.content.edit
import eu.bradshaw.seidr.BuildConfig
import eu.bradshaw.seidr.R
import eu.bradshaw.seidr.update.Versions
import java.time.LocalDate

/** Who's looking, for [Audience] to go by. */
data class Reader(
    val admin: Boolean, val kid: Boolean, val guest: Boolean, val tv: Boolean,
    /** The version code first installed on this device; 0 for one from before that was noted. */
    val since: Long,
)

/** Who an [Announcement] is for. Everything has to hold; what's left out doesn't matter. */
data class Audience(
    val admins: Boolean = false,
    /** Kids are left out unless it's for them too. The guest account always is: it keeps nothing, so would see it for ever. */
    val kids: Boolean = false,
    /** Only who had Seiðr before this version ("1.23.0"), not those it's all new to. */
    val hadBefore: String? = null,
    /** True: only on TVs; false: never on one. */
    val tv: Boolean? = null,
    /** Old news after this day. */
    val until: LocalDate? = null,
) {
    fun includes(r: Reader, today: LocalDate): Boolean =
        !r.guest && (kids || !r.kid) && (!admins || r.admin) && (tv == null || tv == r.tv) &&
            (hadBefore == null || r.since < Versions.parse(hadBefore)!!.copy(beta = 1).code) && (until == null || !today.isAfter(until))
}

/**
 * Something Seiðr has to say, in Home's Featured section until it's been read. It comes with the app: nothing is fetched.
 * [id] is kept when it's read, so never change one, or use it again.
 */
data class Announcement(val id: String, @StringRes val title: Int, @StringRes val text: Int, val audience: Audience, val link: String? = null)

/** Every [Announcement], newest first. To make one: its words in `strings_featured`, and a line here. */
object Announcements {
    /** The discussion where people say they use Seiðr, for every app. */
    const val SAY_HELLO = "https://github.com/luke255/seidr/discussions/7"

    val ALL = listOf(
        // Not on TVs, which have nothing to open it with. Linux has it too, under the same id: read on one, it's read on both.
        Announcement("hello", R.string.settings_say_hello, R.string.news_hello_text, Audience(admins = true, tv = false), SAY_HELLO),
        Announcement("linux", R.string.news_linux_title, R.string.news_linux_text, Audience(admins = true, hadBefore = "1.23.0"), "https://seidr.bradshaw.eu"),
    )

    fun forReader(r: Reader, today: LocalDate, all: List<Announcement> = ALL): List<Announcement> = all.filter { it.audience.includes(r, today) }

    /** The version code first installed on this device, noted the first time it's asked; 0 if there was one before that. */
    fun since(context: Context): Long {
        val prefs = context.getSharedPreferences("device", Context.MODE_PRIVATE)
        if (!prefs.contains(SINCE)) {
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            prefs.edit { putLong(SINCE, if (info.firstInstallTime == info.lastUpdateTime) BuildConfig.VERSION_CODE.toLong() else 0L) }
        }
        return prefs.getLong(SINCE, 0L)
    }
    private const val SINCE = "firstVersion"
}
