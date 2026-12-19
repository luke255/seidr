package eu.bradshaw.seidr

import androidx.compose.ui.res.stringResource
import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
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
import eu.bradshaw.seidr.ui.MainScreen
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

    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        // Local network granted: a server on the LAN is reachable now, and Connect can start.
        if (result[Manifest.permission.ACCESS_LOCAL_NETWORK] == true) {
            graph.sync.request()
            graph.connect.onLanGranted()
        }
    }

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
        // Browsing as a kid starts or ends: every tab back to its root, so no screen
        // keeps what it loaded from the other library. Not on recreation (unfolding).
        lifecycleScope.launch {
            graph.kidView.collect { if (nav.kidView !== it) { nav.kidView = it; nav.reset() } }
        }
        // The same when someone else takes over.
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
                    AskPermissions()
                    val who = asking
                    if (who != null) {
                        eu.bradshaw.seidr.ui.accounts.WhoScreen(graph, who)
                        GuestDialogs(graph.connect)
                    } else if (active == null) {
                        SignedOutScreen(graph, nav)
                    } else {
                        // Browsing as a kid starts or ends: every screen comes back fresh, reading the other library.
                        val view by graph.kidView.collectAsStateWithLifecycle()
                        androidx.compose.runtime.key(view, active?.id) { MainScreen(graph, nav) }
                        // Anyone may play here while it's in use too (Settings.anyonePlays), and may have a code to compare.
                        GuestDialogs(graph.connect)
                        FirstRunPrompts()
                        AskNearby()
                    }
                    // A server asks for a certificate the system picker can't give (ClientCert.offer).
                    eu.bradshaw.seidr.ui.components.CertOffer(graph)
                    eu.bradshaw.seidr.ui.components.CertLinkDialog(graph)
                }
            }
            }
        }
    }

    /** Notifications, and (Android 17) Nearby devices, which Connect needs signed in or out. */
    @androidx.compose.runtime.Composable
    private fun AskPermissions() {
        androidx.compose.runtime.LaunchedEffect(Unit) {
            val wanted = buildList {
                add(Manifest.permission.POST_NOTIFICATIONS)
                if (android.os.Build.VERSION.SDK_INT >= 37) add(Manifest.permission.ACCESS_LOCAL_NETWORK)
            }.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
            if (wanted.isNotEmpty()) permissions.launch(wanted.toTypedArray())
        }
    }

    /** For queues shared over Bluetooth, once there's someone on the server to share with. Where Nearby devices is allowed already, Android doesn't ask again. */
    @androidx.compose.runtime.Composable
    private fun AskNearby() {
        val others by graph.share.othersHere.collectAsStateWithLifecycle(false)
        androidx.compose.runtime.LaunchedEffect(others) {
            if (!others || !graph.share.allowed) return@LaunchedEffect
            val missing = eu.bradshaw.seidr.share.Nearby.missing(this@MainActivity)
            if (missing.isNotEmpty()) permissions.launch(missing.toTypedArray())
        }
    }

    @androidx.compose.runtime.Composable
    private fun FirstRunPrompts() {
        // The prompt is about phone battery managers; TVs are on mains power.
        var showBattery by remember {
            mutableStateOf(!graph.settings.batteryPromptShown && !isBatteryExempt(this) && !eu.bradshaw.seidr.ui.isTv(this))
        }
        if (showBattery) {
            AlertDialog(
                onDismissRequest = { showBattery = false; graph.settings.batteryPromptShown = true },
                title = { Text(stringResource(R.string.main_battery_title)) },
                text = { Text(stringResource(R.string.main_battery_text)) },
                confirmButton = {
                    TextButton(onClick = {
                        showBattery = false
                        graph.settings.batteryPromptShown = true
                        requestBatteryExemption(this)
                    }) { Text(stringResource(R.string.main_battery_allow)) }
                },
                dismissButton = {
                    TextButton(onClick = { showBattery = false; graph.settings.batteryPromptShown = true }) { Text(stringResource(R.string.vis_not_now)) }
                },
            )
        }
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
