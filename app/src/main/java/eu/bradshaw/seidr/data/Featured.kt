package eu.bradshaw.seidr.data

import android.content.Context
import androidx.core.content.edit
import eu.bradshaw.seidr.data.api.Playlist
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import java.time.LocalDate
import java.time.MonthDay

/** The part of every year a playlist is for, both days included. It may go over New Year. */
data class Season(val from: MonthDay, val to: MonthDay) {
    /** The year the season [today] falls in began; null out of season. */
    fun began(today: LocalDate): Int? {
        val day = MonthDay.from(today)
        return when {
            from <= to -> today.year.takeIf { day in from..to }
            day >= from -> today.year
            day <= to -> today.year - 1
            else -> null
        }
    }

    /** "11-25/12-25", as it's kept. */
    override fun toString() = "%02d-%02d/%02d-%02d".format(java.util.Locale.ROOT, from.monthValue, from.dayOfMonth, to.monthValue, to.dayOfMonth)

    companion object {
        private val FORM = Regex("""(\d\d)-(\d\d)/(\d\d)-(\d\d)""")
        fun parse(text: String?): Season? {
            val (a, b, c, d) = text?.let(FORM::matchEntire)?.destructured ?: return null
            return runCatching { Season(MonthDay.of(a.toInt(), b.toInt()), MonthDay.of(c.toInt(), d.toInt())) }.getOrNull()
        }
    }
}

/** One thing in Home's Featured section. */
sealed interface Featured {
    val key: String
    /** What hiding it hides. */
    val hides: List<String>

    /** This season's Wrapped!. [banner]: its story hasn't played yet, so it's the invitation to it. */
    data class Year(val wrapped: Wrapped, val banner: Boolean) : Featured {
        override val key get() = "wrapped"
        override val hides get() = listOf(FeaturedRules.year(wrapped.year))
    }
    /** What Seiðr has to say, all together. */
    data class News(val news: List<Announcement>) : Featured {
        override val key get() = "news"
        override val hides get() = news.map { FeaturedRules.news(it.id) }
    }
    data class OfPlaylist(val playlist: Playlist, override val hides: List<String>) : Featured {
        override val key get() = playlist.id
    }
}

/**
 * What Home features (pure, tested), and how it's kept: one entry for each thing among a person's synced
 * settings ([SyncedRules]), the same on Linux.
 *
 * In their public list (`Seidr: Profile`), about their own playlists: [SEASON] + id is the part of the year it's for
 * ([Season]), and [FEATURE] + id is when a week of being featured for everyone ends (ms). An entry only counts for a
 * playlist its owner says it of. Seiðr offers featuring to admins only; the server doesn't tell anyone else who they
 * are, so nothing here can check it.
 *
 * In their private one (`Seidr: Settings`): [HIDE] + what they've hidden. That names the year, or the end of the week,
 * so the next one shows.
 */
object FeaturedRules {
    const val SEASON = "season."
    const val FEATURE = "featured."
    const val HIDE = "hide."
    const val WEEK_MS = 7 * 24 * 60 * 60_000L
    /** Another device's clock may be ahead. */
    private const val SLACK_MS = 24 * 60 * 60_000L

    fun isOne(name: String) = isPublic(name) || name.startsWith(HIDE)
    /** Goes in the list others can read. */
    fun isPublic(name: String) = name.startsWith(SEASON) || name.startsWith(FEATURE)

    fun year(year: Int) = "wrapped:$year"
    fun news(id: String) = "news:$id"
    private fun week(id: String, until: Long) = "featured:$id:$until"
    private fun season(id: String, began: Int) = "season:$id:$began"

    /** Everyone's entries about their own playlists, by lowercased username: [mine] for [me], as it's newer here, and what the listing [all] has for the rest. */
    fun everyones(all: List<Playlist>, me: String?, mine: Map<String, JsonElement>): Map<String, Map<String, JsonElement>> =
        all.filter { SyncedList.of(it.name) == SyncedList.PROFILE && it.owner != null }.sortedBy { it.created.orEmpty() }
            .distinctBy { owner(it.owner) }
            .associate { pl -> owner(pl.owner) to SyncedRules.read(SyncedList.PROFILE, pl.comment).filterKeys(::isPublic).mapValues { it.value.value } } +
            listOfNotNull(me?.let { owner(it) to mine.filterKeys(::isPublic) })

    private fun owner(name: String?) = name.orEmpty().trim().lowercase()

    /** The season [p]'s owner gave it. */
    fun season(p: Playlist, said: Map<String, Map<String, JsonElement>>): Season? =
        Season.parse((said[owner(p.owner)]?.get(SEASON + p.id) as? JsonPrimitive)?.contentOrNull)

    /** When [p]'s week ends, while it lasts. Never more than a week, whatever it says. */
    fun until(p: Playlist, said: Map<String, Map<String, JsonElement>>, now: Long): Long? =
        (said[owner(p.owner)]?.get(FEATURE + p.id) as? JsonPrimitive)?.longOrNull?.takeIf { p.public && it > now && it <= now + WEEK_MS + SLACK_MS }

    /**
     * What to show, in order: this season's Wrapped! ([wrapped]: theirs, newest first; [played]: the years whose story has),
     * [news], then [playlists] being featured, the newest week first, and those in season.
     */
    fun items(
        playlists: List<Playlist>, said: Map<String, Map<String, JsonElement>>, hidden: Set<String>,
        wrapped: List<Wrapped>, played: Set<Int>, news: List<Announcement>, today: LocalDate, now: Long,
    ): List<Featured> = buildList {
        wrapped.firstOrNull()?.takeIf { it.stats.final && WrappedRules.isCurrent(it.year, today) && year(it.year) !in hidden }
            ?.let { add(Featured.Year(it, banner = it.year !in played)) }
        news.filter { news(it.id) !in hidden }.takeIf { it.isNotEmpty() }?.let { add(Featured.News(it)) }
        val weeks = playlists.mapNotNull { p -> until(p, said, now)?.let { p to it } }.sortedByDescending { it.second }
        val seasons = playlists.mapNotNull { p -> season(p, said)?.began(today)?.let { p to season(p.id, it) } }.toMap()
        val shown = HashSet<String>()
        for ((p, until) in weeks) {
            if (week(p.id, until) in hidden) continue
            shown += p.id
            // In season as well: hiding it is hiding it.
            add(Featured.OfPlaylist(p, listOfNotNull(week(p.id, until), seasons[p])))
        }
        for ((p, hide) in seasons) if (p.id !in shown && hide !in hidden) add(Featured.OfPlaylist(p, listOf(hide)))
    }
}

/** What each person has said about [FeaturedRules]' things, by the synced names, for `SettingsSync` to share. */
class FeaturedStore(context: Context, private val user: StateFlow<String?>, scope: CoroutineScope) {
    private val prefs = context.getSharedPreferences("featured", Context.MODE_PRIVATE)

    private val _said = MutableStateFlow(read(user.value))
    val said: StateFlow<Map<String, JsonElement>> = _said.asStateFlow()

    init {
        scope.launch { user.drop(1).collect { _said.value = read(it) } }
    }

    /** Nothing's been kept here for [user] yet, not even that there's nothing. */
    fun isNew(user: String) = !prefs.contains(user)

    fun read(user: String?): Map<String, JsonElement> =
        user?.let { prefs.getString(it, null) }?.let { runCatching { Json.parseToJsonElement(it) as? JsonObject }.getOrNull() }.orEmpty()

    /** [changes]: null takes one back. */
    fun take(user: String, changes: Map<String, JsonElement?>) {
        val now = read(user) - changes.keys + changes.mapNotNull { (k, v) -> v?.let { k to it } }
        prefs.edit { putString(user, JsonObject(now).toString()) }
        if (user == this.user.value) _said.value = now
    }

    /** They've signed out. Kept, it would come back as new the next time, over what's changed since. */
    fun forget(user: String) {
        prefs.edit { remove(user) }
        if (user == this.user.value) _said.value = emptyMap()
    }

    private fun set(vararg changes: Pair<String, JsonElement?>) { user.value?.let { take(it, changes.toMap()) } }

    fun hide(what: List<String>, on: Boolean = true) = set(*what.map { FeaturedRules.HIDE + it to if (on) JsonPrimitive(true) else null }.toTypedArray())
    fun setSeason(playlist: String, season: Season?) = set(FeaturedRules.SEASON + playlist to season?.let { JsonPrimitive(it.toString()) })
    /** For everyone, for a week from now; or no longer. */
    fun feature(playlist: String, on: Boolean) =
        set(FeaturedRules.FEATURE + playlist to if (on) JsonPrimitive(System.currentTimeMillis() + FeaturedRules.WEEK_MS) else null)

    /** The deleted playlist [old] is back as [new]. */
    fun restored(old: String, new: String) {
        val was = _said.value
        set(*listOf(FeaturedRules.SEASON, FeaturedRules.FEATURE).filter { it + old in was }
            .flatMap { listOf(it + old to null, it + new to was[it + old]) }.toTypedArray())
    }

    companion object {
        /** What's hidden, of [said]. */
        fun hidden(said: Map<String, JsonElement>): Set<String> = said.filter { (k, v) -> k.startsWith(FeaturedRules.HIDE) && (v as? JsonPrimitive)?.booleanOrNull == true }
            .keys.mapTo(HashSet()) { it.removePrefix(FeaturedRules.HIDE) }
    }
}
