package eu.bradshaw.seidr.update

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive

/**
 * Version names and codes. A release is `major.minor.patch`; a beta of it is
 * `major.minor.patch-beta.N` (N from 1 to 98), which comes after everything
 * before that release and before the release itself. The code (worked out the
 * same way in app/build.gradle.kts) is
 * major·1 000 000 + minor·10 000 + patch·100 + (N, or 99 for the release).
 * Until 1.17.1 codes were major·10 000 + minor·100 + patch, all far below these.
 */
object Versions {
    private val NAME = Regex("""v?(\d+)\.(\d+)\.(\d+)(?:-beta\.(\d+))?""")
    private const val RELEASE = 99

    data class Version(val major: Int, val minor: Int, val patch: Int, val beta: Int?) {
        val code: Long get() = major * 1_000_000L + minor * 10_000L + patch * 100L + (beta ?: RELEASE)
        /** The release this is (or is a beta of): its CHANGELOG.md section. */
        val base: String get() = "$major.$minor.$patch"
    }

    /** [name] (a tag's leading `v` allowed), or null if it isn't a version this scheme can number. */
    fun parse(name: String): Version? {
        val m = NAME.matchEntire(name.trim()) ?: return null
        val (major, minor, patch) = m.groupValues.drop(1).take(3).map { it.toIntOrNull() ?: return null }
        val beta = m.groupValues[4].takeIf { it.isNotEmpty() }?.let { it.toIntOrNull() ?: return null }
        if (minor >= 100 || patch >= 100 || (beta != null && beta !in 1 until RELEASE)) return null
        return Version(major, minor, patch, beta)
    }

    fun isBeta(name: String): Boolean = parse(name)?.beta != null

    /** The CHANGELOG.md section [name] belongs to: a beta's is its release's. */
    fun base(name: String): String = parse(name)?.base ?: name

    /**
     * From GitHub's list of releases (`GET /repos/{repo}/releases`), the
     * `version.json` of the newest one, beta or not, newer than [ours]; null if
     * none is. Drafts, and anything without a version.json or a version for a
     * tag, don't count.
     */
    fun newest(releasesJson: String, ours: Long): String? =
        Json.parseToJsonElement(releasesJson).jsonArray.mapNotNull { element ->
            val release = element as? JsonObject ?: return@mapNotNull null
            if (release["draft"]?.jsonPrimitive?.booleanOrNull != false) return@mapNotNull null
            val version = release["tag_name"]?.jsonPrimitive?.contentOrNull?.let(::parse) ?: return@mapNotNull null
            val url = (release["assets"] as? JsonArray).orEmpty()
                .mapNotNull { it as? JsonObject }
                .firstOrNull { it["name"]?.jsonPrimitive?.contentOrNull == "version.json" }
                ?.get("browser_download_url")?.jsonPrimitive?.contentOrNull
                ?: return@mapNotNull null
            (version.code to url).takeIf { version.code > ours }
        }.maxByOrNull { it.first }?.second
}
