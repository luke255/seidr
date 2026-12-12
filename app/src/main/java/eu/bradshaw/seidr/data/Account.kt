package eu.bradshaw.seidr.data

import android.content.Context
import android.util.Log
import eu.bradshaw.seidr.Graph
import eu.bradshaw.seidr.R
import eu.bradshaw.seidr.data.api.ResponseStore
import eu.bradshaw.seidr.data.api.SubsonicClient
import eu.bradshaw.seidr.data.api.ok
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.getAndUpdate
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
                if (needsLanPermission(context)) "\n" + context.getString(R.string.account_lan_permission) else ""
        }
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

    /**
     * Opens a read-only [KidView] of [kid] for an admin: checks the admin role
     * and the kid's login, and fetches their lists first so screens open on
     * the kid's view, not an empty one. Returns an error message, or null.
     */
    suspend fun viewAs(graph: Graph, kid: KidLogin): String? {
        val own = graph.settings.server.value?.takeIf { !it.isKid } ?: return graph.app.getString(R.string.account_not_grownup)
        when (isAdmin(graph, own)) {
            null -> return graph.app.getString(R.string.account_own_check_failed)
            false -> return graph.app.getString(R.string.account_admin_only)
            true -> {}
        }
        val view = KidView(ServerConfig(own.url, kid.username, kid.password, kidOf = own.username, guest = kid.guest), graph)
        try {
            view.kids.refresh()
        } catch (e: Exception) {
            view.close()
            if (e is CancellationException) throw e
            return graph.app.getString(R.string.account_view_failed, kid.username, e.message ?: e.javaClass.simpleName)
        }
        if (graph.settings.server.value != own) { view.close(); return graph.app.getString(R.string.account_someone_else) }
        graph.kidView.getAndUpdate { view }?.close()
        return null
    }

    fun needsLanPermission(context: Context): Boolean =
        android.os.Build.VERSION.SDK_INT >= 37 &&
            context.checkSelfPermission(android.Manifest.permission.ACCESS_LOCAL_NETWORK) != android.content.pm.PackageManager.PERMISSION_GRANTED
}
