package eu.bradshaw.seidr.data

import android.content.Context
import android.util.Log
import eu.bradshaw.seidr.Graph
import eu.bradshaw.seidr.R
import eu.bradshaw.seidr.data.api.ResponseStore
import eu.bradshaw.seidr.data.api.SubsonicClient
import eu.bradshaw.seidr.data.api.SubsonicException
import eu.bradshaw.seidr.data.api.ok
import kotlinx.coroutines.CancellationException
import java.io.File

/** Checking logins before they're used: from the login form, or from another device over Connect. `Accounts` signs them in. */
object Account {
    /**
     * Pings [config] with a throwaway client. Returns an error message, or null if
     * the server answered. Doesn't sign in: saving the config switches the whole app over.
     */
    suspend fun probe(graph: Graph, context: Context, config: ServerConfig): String? {
        val probe = SubsonicClient({ config }, "", graph.baseHttp, ResponseStore(File(context.cacheDir, "login-probe")), graph.status)
        return try {
            val r = probe.strict.ping().ok()
            Log.i("Login", "connected to ${r.type} ${r.serverVersion}")
            null
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            context.getString(R.string.account_connect_failed, config.url, e.message ?: e.javaClass.simpleName) +
                (if (e is SubsonicException && e.code in LOGIN_REFUSED && takesApiKeys(probe)) "\n" + context.getString(R.string.account_api_key) else "") +
                // Not if it answered: it's been reached.
                if (e !is SubsonicException && Permissions.lan(context).isNotEmpty()) "\n" + context.getString(R.string.account_lan_permission) else ""
        }
    }

    /**
     * Whether to say, before signing in with [config], that Seiðr will put playlists of its own on the server. Not if they're
     * there, nor for a kid or the guest here, whose grown-up was told. If the server can't say, they're told.
     */
    suspend fun tellOfLists(graph: Graph, config: ServerConfig): Boolean {
        if (config.kidOf != null || graph.settings.profiles.value.any {
                it.kidOf != null && ProfileRules.urlKey(it.url) == ProfileRules.urlKey(config.url) && it.username.trim().equals(config.username.trim(), ignoreCase = true)
            }) return false
        return try {
            HiddenLists.newTo(graph.client.strictFor(config).getPlaylists().ok().playlists?.playlist.orEmpty(), config.username)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Log.i("Login", "couldn't look for Seiðr's playlists: $e")
            true
        }
    }

    /** Whether the server takes [config]'s password; null if it couldn't be asked. */
    suspend fun accepted(graph: Graph, context: Context, config: ServerConfig): Boolean? = try {
        SubsonicClient({ config }, "", graph.baseHttp, ResponseStore(File(context.cacheDir, "login-probe")), graph.status).strict.ping().ok()
        true
    } catch (e: Exception) {
        if (e is CancellationException) throw e
        if (e is SubsonicException) false else null
    }

    /** Subsonic's and OpenSubsonic's codes for a login that won't do. */
    private val LOGIN_REFUSED = setOf(40, 41, 42, 44)

    /**
     * Whether the server has API keys. LMS wants one instead of the account's password, and takes
     * it in the password's place, so Seiðr needs no other way to sign in. It answers this to anyone.
     */
    private suspend fun takesApiKeys(probe: SubsonicClient): Boolean = try {
        probe.strict.getOpenSubsonicExtensions().ok().openSubsonicExtensions.any { it.name == "apiKeyAuthentication" }
    } catch (e: Exception) {
        if (e is CancellationException) throw e
        false
    }

    /**
     * Checks a kid's login before a grown-up's device keeps it: the server
     * accepts it, and it isn't an admin. Returns an error message, or null.
     */
    suspend fun probeKid(graph: Graph, context: Context, config: ServerConfig): String? {
        probe(graph, context, config)?.let { return it }
        val probe = SubsonicClient({ config }, "", graph.baseHttp, ResponseStore(File(context.cacheDir, "login-probe")), graph.status)
        val user = try {
            probe.strict.getUser(config.username).ok().user
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            return context.getString(R.string.account_check_failed_why, config.username, e.message ?: e.javaClass.simpleName)
        }
        return when {
            user == null -> context.getString(R.string.account_check_failed, config.username)
            user.adminRole -> context.getString(R.string.account_kid_is_admin, config.username)
            else -> null
        }
    }

    /** What came of making an account on the server. */
    sealed interface Created {
        data class Done(val config: ServerConfig) : Created
        /** There's already someone called that; a new password would take them over, so ask first. */
        data object Exists : Created
        data class Failed(val message: String) : Created
    }

    /**
     * Makes a kid's or guest's account called [username] on the server, as the
     * admin in use, with a password nobody needs to know: this device keeps it
     * and signs other devices in with it. One that's there already gets a new
     * password only with [takeOver] (it was made here before, and forgotten);
     * an admin never does.
     */
    suspend fun createLogin(graph: Graph, username: String, takeOver: Boolean): Created {
        val own = graph.settings.server.value ?: return Created.Failed(graph.app.getString(R.string.account_not_grownup))
        val api = NavidromeApi(graph.baseHttp) { own }
        val password = ByteArray(24).also { java.security.SecureRandom().nextBytes(it) }
            .let { java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(it) }
        return try {
            val there = api.user(username)
            when {
                there == null -> api.createUser(username, password)
                there.isAdmin -> return Created.Failed(graph.app.getString(R.string.account_kid_is_admin, there.username))
                !takeOver -> return Created.Exists
                else -> api.setPassword(there, password)
            }
            Created.Done(ServerConfig(own.url, there?.username ?: username, password))
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Created.Failed(graph.app.getString(R.string.accounts_create_failed, username, e.message ?: e.javaClass.simpleName))
        }
    }

    /** Whether [config]'s login is a server admin (strict: null if the server can't say). */
    suspend fun isAdmin(graph: Graph, config: ServerConfig): Boolean? =
        try {
            graph.client.strictFor(config).getUser(config.username).ok().user?.adminRole
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            null
        }
}
