package eu.bradshaw.seidr

import androidx.compose.ui.res.stringResource
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.bradshaw.seidr.data.Permissions
import eu.bradshaw.seidr.ui.MainScreen
import eu.bradshaw.seidr.ui.components.PermissionPrompts
import eu.bradshaw.seidr.ui.components.UpdateDialog
import eu.bradshaw.seidr.ui.Navigator
import eu.bradshaw.seidr.ui.Route
import eu.bradshaw.seidr.ui.HeldArrow
import eu.bradshaw.seidr.ui.Tab
import eu.bradshaw.seidr.ui.screens.GuestDialogs
import eu.bradshaw.seidr.ui.screens.SignedOutScreen
import eu.bradshaw.seidr.ui.screens.isBatteryExempt
import eu.bradshaw.seidr.ui.screens.requestBatteryExemption
import eu.bradshaw.seidr.ui.theme.SeidrTheme
import eu.bradshaw.seidr.ui.theme.ThemeChoice
import eu.bradshaw.seidr.update.Updater
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val nav: Navigator by viewModels()
    private val graph by lazy { Graph.get(this) }

    /** Nearby devices (Android 17) wasn't granted when last looked, so something may be waiting for it. */
    private var lanMissing = false

    override fun onCreate(savedInstanceState: Bundle?) {
        // Light icons whatever the phone's own mode: the app is always dark.
        val bars = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        enableEdgeToEdge(bars, bars)
        super.onCreate(savedInstanceState)
        handleIntent(intent)
        // A server asked for a client certificate and none is chosen: the system picker,
        // once per launch, and only while Seiðr is on screen.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                graph.clientCert.requested.collect { if (it) graph.clientCert.choose(this@MainActivity, unprompted = true) }
            }
        }
        // Someone else takes over: every tab back to its root, so no screen keeps what
        // it loaded from the other library. Not on recreation (unfolding).
        lifecycleScope.launch {
            graph.settings.active.collect { p -> if (nav.account != p?.id) { if (nav.account != null) nav.reset(); nav.account = p?.id } }
        }
        setContent {
            val active by graph.settings.active.collectAsStateWithLifecycle()
            val asking by graph.accounts.asking.collectAsStateWithLifecycle()
            // Playing for someone else: their colour.
            val theme by graph.theme.collectAsStateWithLifecycle()
            val tv = remember { eu.bradshaw.seidr.ui.isTv(this) }
            androidx.compose.runtime.CompositionLocalProvider(eu.bradshaw.seidr.ui.LocalIsTv provides tv) {
            SeidrTheme(theme) {
                Surface(Modifier.fillMaxSize()) {
                    val who = asking
                    if (who != null) {
                        eu.bradshaw.seidr.ui.accounts.WhoScreen(graph, who)
                        GuestDialogs(graph.connect)
                    } else if (active == null) {
                        SignedOutScreen(graph, nav)
                    } else {
                        androidx.compose.runtime.key(active?.id) { MainScreen(graph, nav) }
                        // Anyone may play here while it's in use too (Settings.anyonePlays), and may have a code to compare.
                        GuestDialogs(graph.connect)
                        PermissionPrompts(graph) { batteryPrompt() }
                    }
                    // A server asks for a certificate the system picker can't give (ClientCert.offer).
                    eu.bradshaw.seidr.ui.components.CertOffer(graph)
                    eu.bradshaw.seidr.ui.components.CertLinkDialog(graph)
                    UpdateDialog()
                }
            }
            }
        }
    }

    /** Phones' battery managers; TVs are on mains power. True while it's up. */
    @androidx.compose.runtime.Composable
    private fun batteryPrompt(): Boolean {
        var show by remember {
            mutableStateOf(!graph.settings.batteryPromptShown && !isBatteryExempt(this) && !eu.bradshaw.seidr.ui.isTv(this))
        }
        if (!show) return false
        fun done() { show = false; graph.settings.batteryPromptShown = true }
        AlertDialog(
            onDismissRequest = ::done,
            title = { Text(stringResource(R.string.main_battery_title)) },
            text = { Text(stringResource(R.string.main_battery_text)) },
            confirmButton = { TextButton(onClick = { done(); requestBatteryExemption(this) }) { Text(stringResource(R.string.main_battery_allow)) } },
            dismissButton = { TextButton(onClick = ::done) { Text(stringResource(R.string.vis_not_now)) } },
        )
        return true
    }

    // Lint reads the override as a call into androidx-internal API; it is the platform method.
    @android.annotation.SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean = HeldArrow.drops(event) || super.dispatchKeyEvent(event)

    override fun onStart() {
        super.onStart()
        graph.player.connect()
    }

    override fun onResume() {
        super.onResume()
        inForeground = true
        // Granted just now, here or in Android's settings: a server on the LAN is reachable, and Connect can start.
        val missing = Permissions.lan(this).isNotEmpty()
        if (lanMissing && !missing) { graph.sync.request(); graph.connect.onLanGranted() }
        lanMissing = missing
        if (nowPlayingDue) {
            nowPlayingDue = false
            if (graph.accounts.playback?.playing == true) nav.requestNowPlaying = true
        }
        Updater.check(this)
    }

    override fun onPause() {
        inForeground = false
        super.onPause()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        val data = intent?.data
        if (intent?.action == Intent.ACTION_VIEW && data?.scheme == "seidr-cert" && data.host == "client-cert") {
            // Handled once: it carries a key, and recreation mustn't offer it again.
            setIntent(Intent(this, MainActivity::class.java))
            lifecycleScope.launch {
                val result = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { graph.clientCert.offerLink(data) }
                if (result !is eu.bradshaw.seidr.data.ClientCert.Import.Done) {
                    android.widget.Toast.makeText(this@MainActivity, R.string.cert_link_unreadable, android.widget.Toast.LENGTH_LONG).show()
                }
            }
            return
        }
        if (intent?.action == android.provider.MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH) {
            // Playing what another device sent, with that person's login: nothing's picked here.
            if (graph.guest.value == null) graph.player.playFromSearch(intent.getStringExtra(android.app.SearchManager.QUERY).orEmpty())
            return
        }
        when (intent?.getStringExtra("open")) {
            "downloads" -> nav.open(Tab.LIBRARY, Route.Downloads)
            "nowplaying" -> { nowPlayingDue = false; nav.requestNowPlaying = true }
        }
    }

    companion object {
        /** Resumed: an update offer or install confirmation can show now (Updater, UpdateReceiver). */
        @Volatile var inForeground = false

        /** Music came from another device, and Now Playing hasn't been shown for it yet (`ConnectSession.showOnTv`). */
        @Volatile var nowPlayingDue = false
    }
}
