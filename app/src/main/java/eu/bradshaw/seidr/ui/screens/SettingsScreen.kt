package eu.bradshaw.seidr.ui.screens

import eu.bradshaw.seidr.Demo
import eu.bradshaw.seidr.R
import androidx.compose.ui.res.stringResource
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings as AndroidSettings
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material.icons.outlined.BatteryChargingFull
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.LightMode
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Lyrics
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material.icons.outlined.RestoreFromTrash
import androidx.compose.material.icons.outlined.Autorenew
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Flag
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.NewReleases
import androidx.compose.material.icons.outlined.Science
import androidx.compose.material.icons.outlined.SystemUpdate
import androidx.compose.material.icons.outlined.SignalCellularAlt
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.VpnKey
import androidx.compose.material.icons.outlined.WavingHand
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.FileOpen
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.focus.onFocusChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.bradshaw.seidr.BuildConfig
import eu.bradshaw.seidr.data.Announcements
import eu.bradshaw.seidr.data.BadKind
import eu.bradshaw.seidr.data.BadReports
import eu.bradshaw.seidr.ui.LocalActions
import eu.bradshaw.seidr.ui.LocalIsTv
import eu.bradshaw.seidr.ui.Route
import eu.bradshaw.seidr.ui.components.BackTopBar
import eu.bradshaw.seidr.ui.components.CardDivider
import eu.bradshaw.seidr.ui.components.CardGroup
import eu.bradshaw.seidr.ui.components.CardItem
import eu.bradshaw.seidr.ui.components.rememberCertImport
import eu.bradshaw.seidr.ui.components.CardLabel
import eu.bradshaw.seidr.ui.components.ToggleItem
import eu.bradshaw.seidr.ui.components.Chevron
import eu.bradshaw.seidr.ui.components.LocalBottomChrome
import eu.bradshaw.seidr.ui.accounts.AccountsSection
import eu.bradshaw.seidr.ui.accounts.Avatar
import eu.bradshaw.seidr.ui.accounts.SignOutDialog
import eu.bradshaw.seidr.ui.focusRing
import eu.bradshaw.seidr.ui.theme.FallbackChoice
import eu.bradshaw.seidr.ui.theme.ThemeChoice
import eu.bradshaw.seidr.ui.theme.hasSystemColours
import eu.bradshaw.seidr.ui.theme.colorSchemeFor
import eu.bradshaw.seidr.update.Updater
import eu.bradshaw.seidr.update.Versions
import eu.bradshaw.seidr.ui.components.SettingsBackupItems
import eu.bradshaw.seidr.ui.components.TrackSortButton
import androidx.compose.material.icons.automirrored.outlined.Sort
import kotlin.math.roundToInt

@Composable
fun SettingsScreen() {
    val actions = LocalActions.current
    val graph = actions.graph
    val context = LocalContext.current
    val uris = LocalUriHandler.current
    val theme by graph.settings.theme.collectAsStateWithLifecycle()
    var signOut by remember { mutableStateOf(false) }
    val tv = LocalIsTv.current
    val kid = graph.settings.server.collectAsStateWithLifecycle().value?.isKid == true
    val guest = graph.guestAccount
    // Off, only what most people change shows: see each `if (advanced)`.
    val advanced by graph.settings.advanced.collectAsStateWithLifecycle()
    var exempt by remember { mutableStateOf(isBatteryExempt(context)) }
    LifecycleResumeEffect(Unit) { exempt = isBatteryExempt(context); onPauseOrDispose {} }

    Column(Modifier.fillMaxSize()) {
        BackTopBar(stringResource(R.string.settings_title))
        val scroll = rememberScrollState()
        val scope = rememberCoroutineScope()
        Column(Modifier.verticalScroll(scroll)) {
            AccountCard(onSignOut = { signOut = true })
            AccountsSection()

            CardLabel(stringResource(R.string.settings_appearance))
            CardGroup {
                ThemePicker(ThemeChoice.fromKey(theme)) { graph.settings.setTheme(it.key) }
                // The guest account's settings stay put: it's a different person each time.
                graph.settings.active.collectAsStateWithLifecycle().value?.takeIf { !it.guest && advanced }?.let { me ->
                    CardDivider()
                    ToggleItem(Icons.Filled.Devices, stringResource(R.string.settings_theme_here), stringResource(R.string.settings_theme_here_hint),
                        graph.settings.themeHere.collectAsStateWithLifecycle().value) { graph.settingsSync.setThemeHere(me, it) }
                }
            }

            if (advanced) {
                CardLabel(stringResource(R.string.settings_visualiser))
                CardGroup {
                    CardItem(Icons.Filled.GraphicEq, stringResource(R.string.settings_vis_item), stringResource(R.string.settings_vis_item_hint),
                        trailing = { Chevron() }) { actions.open(Route.Visualiser) }
                }
            }

            // TVs don't download, and the guest streams: downloads are other people's.
            val downloads = !tv && !guest
            if (advanced || downloads) {
                CardLabel(stringResource(if (tv) R.string.settings_playback else R.string.settings_playback_downloads))
                CardGroup {
                    if (advanced) {
                        val evenOut by graph.loudness.on.collectAsStateWithLifecycle()
                        val tagged by graph.loudness.fraction.collectAsStateWithLifecycle()
                        val hint = stringResource(R.string.settings_replay_gain_hint)
                        val chosen by graph.settings.replayGainChoice.collectAsStateWithLifecycle()
                        // "Once most of it is" follows the coverage sentence, so only with it.
                        val auto = if (chosen == null && tagged != null) stringResource(R.string.settings_replay_gain_auto) else null
                        val coverage = tagged?.let { stringResource(R.string.settings_replay_gain_coverage, (it * 100).roundToInt()) }
                        ToggleItem(Icons.AutoMirrored.Outlined.VolumeUp, stringResource(R.string.settings_replay_gain), listOfNotNull(hint, coverage, auto).joinToString(" "), evenOut) {
                            graph.settings.setReplayGain(it)
                        }
                        CardDivider()
                        ToggleItem(Icons.Outlined.LightMode, stringResource(R.string.settings_keep_awake), stringResource(R.string.settings_keep_awake_hint),
                            graph.settings.keepAwake.collectAsStateWithLifecycle().value) { graph.settings.setKeepAwake(it) }
                        CardDivider()
                        ToggleItem(Icons.Outlined.Layers, stringResource(R.string.settings_plays_in_background), stringResource(R.string.settings_plays_in_background_hint),
                            graph.settings.playsInBackground.collectAsStateWithLifecycle().value) { graph.settings.setPlaysInBackground(it) }
                        // The guest account is whoever's visiting, on as many devices as there are visitors.
                        if (!guest) {
                            CardDivider()
                            ToggleItem(Icons.Filled.Sync, stringResource(R.string.settings_one_queue), stringResource(R.string.settings_one_queue_hint),
                                graph.settings.oneQueue.collectAsStateWithLifecycle().value) { graph.settings.setOneQueue(it) }
                        }
                        // Whose device it is isn't a kid's to say.
                        if (!kid) {
                            CardDivider()
                            ToggleItem(Icons.Filled.Devices, stringResource(R.string.settings_anyone_plays), stringResource(R.string.settings_anyone_plays_hint),
                                graph.settings.anyonePlays.collectAsStateWithLifecycle().value) { graph.settings.setAnyonePlays(it) }
                        }
                        // TVs are on mains power, and never on mobile data.
                        if (!tv) {
                            CardDivider()
                            CardItem(
                                Icons.Outlined.BatteryChargingFull, stringResource(R.string.settings_background_playback),
                                stringResource(if (exempt) R.string.settings_battery_off else R.string.settings_battery_tap),
                                trailing = {
                                    if (exempt) Icon(Icons.Filled.CheckCircle, stringResource(R.string.settings_on), tint = MaterialTheme.colorScheme.primary)
                                    else Chevron()
                                },
                            ) { requestBatteryExemption(context) }
                            CardDivider()
                            MobileStreamingItem()
                        }
                    }
                    if (advanced && downloads) CardDivider()
                    if (downloads) CardItem(Icons.Outlined.Download, stringResource(R.string.settings_downloads_storage), stringResource(R.string.settings_downloads_storage_hint),
                        trailing = { Chevron() }) { actions.open(Route.Downloads) }
                }
            }

            if (advanced) ClientCertSection()

            // Kids don't keep other kids' logins, or report problems.
            if (!kid) KidAccountsSection()

            if (advanced) {
                // Only admins get other people's private playlists, so only they see this.
                val othersOn by graph.settings.othersPrivatePlaylists.collectAsStateWithLifecycle()
                val anyOthers = graph.library.allPlaylists.collectAsStateWithLifecycle().value.orEmpty().any(graph.library::isOthersPrivate)
                CardLabel(stringResource(R.string.settings_library))
                CardGroup {
                    val sortDefault by graph.settings.playlistSortDefault.collectAsStateWithLifecycle()
                    CardItem(Icons.AutoMirrored.Outlined.Sort, stringResource(R.string.settings_playlist_order), stringResource(R.string.settings_playlist_order_hint),
                        trailing = { TrackSortButton(sortDefault, graph.settings::setPlaylistSortDefault) })
                    if (!kid) {
                        CardDivider()
                        ToggleItem(Icons.Outlined.Lyrics, stringResource(R.string.settings_lyrics_lookup), stringResource(R.string.settings_lyrics_lookup_hint),
                            graph.settings.lyricsLookup.collectAsStateWithLifecycle().value) { graph.settings.setLyricsLookup(it) }
                        CardDivider()
                        CardItem(Icons.Outlined.RestoreFromTrash, stringResource(R.string.deleted_playlists), stringResource(R.string.deleted_playlists_summary),
                            trailing = { Chevron() }) { actions.open(Route.DeletedPlaylists) }
                        if (othersOn || anyOthers) {
                            CardDivider()
                            ToggleItem(Icons.Outlined.Lock, stringResource(R.string.settings_others_private),
                                stringResource(R.string.settings_others_private_hint), othersOn) {
                                graph.settings.setOthersPrivatePlaylists(it)
                            }
                        }
                    }
                }
            }

            if (advanced && !kid) {
            CardLabel(stringResource(R.string.settings_reporting))
            val badOn by graph.settings.badReports.collectAsStateWithLifecycle()
            val found by graph.bad.playlists.collectAsStateWithLifecycle()
            val allLoaded by graph.library.allPlaylists.collectAsStateWithLifecycle()
            val missing = BadKind.entries.filter { it !in found }.map { it.playlistName }
            val reportInfo = stringResource(R.string.settings_report_info, BadKind.SONG.playlistName, BadKind.ART.playlistName, BadKind.LYRICS.playlistName)
            val reportMissing = stringResource(R.string.settings_report_missing, missing.joinToString())
            CardGroup {
                ToggleItem(Icons.Outlined.Flag, stringResource(R.string.settings_report_problems), stringResource(R.string.settings_report_problems_hint), badOn) {
                    graph.settings.setBadReports(it)
                }
                Text(
                    buildString {
                        append(reportInfo)
                        if (badOn && allLoaded != null && missing.isNotEmpty()) append(" ").append(reportMissing)
                    },
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 56.dp, end = 16.dp, bottom = 14.dp),
                )
                // Only once the server has any (or it's been switched off, so it can go back on).
                val hideBad by graph.settings.hideBadPlaylists.collectAsStateWithLifecycle()
                if (!hideBad || allLoaded.orEmpty().any { BadReports.isBadPlaylist(it.name) }) {
                    CardDivider()
                    ToggleItem(Icons.Outlined.VisibilityOff, stringResource(R.string.settings_hide_bad),
                        stringResource(R.string.settings_hide_lists_hint, BadKind.SONG.playlistName, BadKind.ART.playlistName, BadKind.LYRICS.playlistName), hideBad) {
                        graph.settings.setHideBadPlaylists(it)
                    }
                }
            }
            }

            CardLabel(stringResource(R.string.settings_about))
            CardGroup {
                // Release builds only: debug builds are another package and don't self-update.
                if (BuildConfig.UPDATE_URL.isNotEmpty()) {
                    val auto by graph.settings.autoUpdate.collectAsStateWithLifecycle()
                    ToggleItem(Icons.Outlined.Autorenew, stringResource(R.string.settings_auto_update), stringResource(R.string.settings_auto_update_hint), auto) {
                        graph.settings.setAutoUpdate(it)
                    }
                    CardDivider()
                    // With the automatic check off, neither betas nor Check for updates shows.
                    // Per device. Only ever up: off on a beta waits for a newer release.
                    if (auto && advanced) {
                        val betas by graph.settings.betas.collectAsStateWithLifecycle()
                        ToggleItem(Icons.Outlined.Science, stringResource(R.string.settings_betas),
                            if (!betas && Versions.isBeta(BuildConfig.VERSION_NAME)) stringResource(R.string.settings_betas_staying, BuildConfig.VERSION_NAME)
                            else stringResource(R.string.settings_betas_hint), betas) {
                            graph.settings.setBetas(it)
                            Updater.channelChanged()
                            (context as? android.app.Activity)?.let(Updater::check)
                        }
                        CardDivider()
                    }
                    if (auto) {
                        var checking by remember { mutableStateOf(false) }
                        val latestMessage = stringResource(R.string.settings_latest_version)
                        val available by Updater.available.collectAsStateWithLifecycle()
                        CardItem(
                            Icons.Outlined.SystemUpdate,
                            stringResource(if (available != null) R.string.settings_install_update else R.string.settings_check_updates),
                            when {
                                checking -> stringResource(R.string.settings_checking)
                                available != null -> stringResource(R.string.settings_version_ready, available.orEmpty())
                                else -> stringResource(R.string.settings_installs_straight_away)
                            },
                            trailing = { if (available != null) NewBadge() },
                        ) {
                            val activity = context as? android.app.Activity ?: return@CardItem
                            if (checking) return@CardItem
                            checking = true
                            Updater.refresh(activity) { version ->
                                checking = false
                                if (version == null) actions.toast(latestMessage)
                            }
                        }
                        CardDivider()
                    }
                }
                CardItem(Icons.Outlined.NewReleases, stringResource(R.string.settings_whats_new), stringResource(R.string.settings_whats_new_hint),
                    trailing = { Chevron() }) { actions.open(Route.WhatsNew) }
                CardDivider()
                CardItem(Icons.Outlined.Description, stringResource(R.string.settings_licences), stringResource(R.string.settings_licences_hint),
                    trailing = { Chevron() }) { actions.open(Route.Licences) }
                // Here for whoever goes looking, and announced once to whoever runs the server (Announcements). A TV has nothing to open it with.
                if (!tv && !kid && !guest) {
                    CardDivider()
                    CardItem(Icons.Outlined.WavingHand, stringResource(R.string.settings_say_hello), stringResource(R.string.settings_say_hello_hint)) {
                        runCatching { uris.openUri(Announcements.SAY_HELLO) }.onFailure { actions.toast(Announcements.SAY_HELLO) }
                    }
                }
                if (advanced) {
                    if (!tv && !kid && !guest) {
                        CardDivider()
                        SettingsBackupItems()
                    }
                    CardDivider()
                    CardItem(Icons.Outlined.BugReport, stringResource(R.string.settings_share_log), stringResource(R.string.settings_share_log_hint),
                        trailing = { Chevron() }) { actions.open(Route.Log) }
                    CardDivider()
                    CardItem(Icons.Outlined.Info, stringResource(R.string.settings_app_version, BuildConfig.VERSION_NAME), stringResource(R.string.settings_build, BuildConfig.VERSION_CODE))
                }
            }

            Spacer(Modifier.height(24.dp))
            // The last thing a remote can reach: going to it scrolls to the very end.
            Column(Modifier.onFocusChanged { if (it.hasFocus) scope.launch { scroll.animateScrollTo(scroll.maxValue) } }) {
                CardGroup {
                    ToggleItem(Icons.Outlined.Tune, stringResource(R.string.settings_advanced), stringResource(R.string.settings_advanced_hint), advanced) { on ->
                        val end = scroll.maxValue
                        graph.settings.setAdvanced(on)
                        // What it shows goes in above, so stay with the switch rather than lose it off the bottom.
                        if (on) scope.launch {
                            snapshotFlow { scroll.maxValue }.first { it > end }
                            scroll.scrollTo(scroll.maxValue)
                        }
                    }
                }
            }
            Spacer(Modifier.height(24.dp + LocalBottomChrome.current))
        }
    }

    if (signOut) graph.settings.active.collectAsStateWithLifecycle().value?.let { SignOutDialog(it) { signOut = false } }
}

/** Who's signed in, to which server, with the two things to do about it. */
@Composable
private fun AccountCard(onSignOut: () -> Unit) {
    val actions = LocalActions.current
    val server by actions.graph.settings.server.collectAsStateWithLifecycle()
    val online by actions.graph.status.online.collectAsStateWithLifecycle()
    val unprotected by actions.graph.settings.secretsUnprotected.collectAsStateWithLifecycle()
    val cs = MaterialTheme.colorScheme
    Column(
        Modifier.padding(horizontal = 16.dp, vertical = 8.dp).fillMaxWidth()
            .clip(RoundedCornerShape(20.dp)).background(cs.surfaceContainerHigh).padding(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Avatar(actions.graph, actions.graph.settings.active.collectAsStateWithLifecycle().value, Modifier.size(52.dp))
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(actions.graph.settings.active.collectAsStateWithLifecycle().value?.name ?: server?.username ?: stringResource(R.string.settings_not_signed_in), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(8.dp).clip(CircleShape).background(if (online) Color(0xFF7EE08A) else cs.outline))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        (Demo.host ?: server?.url?.substringAfter("://")?.trimEnd('/')).let { host ->
                            if (server?.guest == true) stringResource(R.string.accounts_server_guest, host ?: stringResource(R.string.settings_not_connected))
                            else if (server?.kidOf != null) stringResource(R.string.settings_server_kid, host ?: stringResource(R.string.settings_not_connected))
                            else host ?: stringResource(R.string.settings_not_connected)
                        },
                        style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        if (unprotected && server != null) {
            Text(stringResource(R.string.settings_secrets_unprotected), style = MaterialTheme.typography.bodyMedium, color = cs.error,
                modifier = Modifier.padding(top = 12.dp))
        }
        Row(Modifier.padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            // A guest only listens here; letting people in is for whoever's account this is under.
            if (server?.guest != true) FilledTonalButton(
                onClick = { actions.open(Route.SignInDevice) },
                contentPadding = ButtonDefaults.ButtonWithIconContentPadding,
                modifier = Modifier.weight(1f).focusRing(CircleShape),
            ) {
                Icon(Icons.Filled.Devices, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.settings_sign_in_device), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            OutlinedButton(onClick = onSignOut) { Text(stringResource(R.string.settings_sign_out)) }
        }
    }
}

/**
 * A client certificate for servers behind a proxy that asks for one (`ClientCert`):
 * from Android's KeyChain, or imported from a file where installing one is blocked.
 * Remove is its own row, so no button sits inside a clickable one (TV focus).
 */
@Composable
private fun ClientCertSection() {
    val graph = LocalActions.current.graph
    val cert = graph.clientCert
    val activity = androidx.activity.compose.LocalActivity.current ?: return
    val label by cert.label.collectAsStateWithLifecycle()
    val import = rememberCertImport(graph)
    val restricted = remember { cert.restricted }
    CardLabel(stringResource(R.string.settings_connection))
    CardGroup {
        // Where Android won't install certificates, the KeyChain picker has nothing: import instead.
        CardItem(
            Icons.Outlined.VpnKey, stringResource(R.string.settings_client_cert),
            label ?: stringResource(if (restricted) R.string.settings_client_cert_hint_restricted else R.string.settings_client_cert_hint),
        ) { if (restricted) import() else cert.choose(activity) }
        CardItem(Icons.Outlined.FileOpen, stringResource(R.string.settings_client_cert_import),
            stringResource(R.string.settings_client_cert_import_hint)) { import() }
        if (label != null) {
            CardItem(Icons.Outlined.Delete, stringResource(R.string.settings_client_cert_remove), null) { cert.clear() }
        }
    }
}

/** Save mobile data: lower-bitrate streams on metered networks (see `StreamQuality`). */
@Composable
private fun MobileStreamingItem() {
    val graph = LocalActions.current.graph
    val on by graph.settings.saveMobileData.collectAsStateWithLifecycle()
    val supported by graph.streamQuality.supported.collectAsStateWithLifecycle()
    LaunchedEffect(on) { if (on) graph.streamQuality.check() }
    ToggleItem(
        Icons.Outlined.SignalCellularAlt, stringResource(R.string.settings_save_mobile_data),
        stringResource(if (on && supported == false) R.string.settings_mobile_unsupported else R.string.settings_save_mobile_data_hint),
        on,
    ) { graph.settings.setSaveMobileData(it) }
}

@Composable
private fun NewBadge() {
    Text(
        stringResource(R.string.settings_new_badge), style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.onTertiary,
        modifier = Modifier.clip(CircleShape).background(MaterialTheme.colorScheme.tertiary).padding(horizontal = 10.dp, vertical = 3.dp),
    )
}

@Composable
private fun ThemePicker(chosen: ThemeChoice, onSelect: (ThemeChoice) -> Unit) {
    val context = LocalContext.current
    val selected = if (chosen == ThemeChoice.SYSTEM && !hasSystemColours) FallbackChoice else chosen
    val swatches = remember(context) { ThemeChoice.entries.associateWith { colorSchemeFor(it, context).primary } }
    Column(Modifier.padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.settings_colour), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
            Text(
                when (selected) {
                    ThemeChoice.SYSTEM -> stringResource(R.string.settings_theme_system)
                    ThemeChoice.NEUTRAL -> stringResource(R.string.settings_theme_neutral)
                    else -> stringResource(selected.labelRes)
                },
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        FlowRow(
            Modifier.fillMaxWidth().padding(top = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            ThemeChoice.entries.filter { it != ThemeChoice.SYSTEM || hasSystemColours }.forEach { choice ->
                val isSelected = choice == selected
                val label = stringResource(choice.labelRes)
                val fill = if (choice == ThemeChoice.NEUTRAL) Color(0xFF2C2C2C) else swatches.getValue(choice)
                Box(
                    Modifier.size(42.dp)
                        .focusRing(CircleShape)
                        .border(2.dp, if (isSelected) MaterialTheme.colorScheme.onSurface else Color.Transparent, CircleShape)
                        .padding(4.dp)
                        .clip(CircleShape)
                        .background(fill)
                        .then(if (choice == ThemeChoice.NEUTRAL) Modifier.border(1.dp, MaterialTheme.colorScheme.outline, CircleShape) else Modifier)
                        .selectable(isSelected, role = Role.RadioButton) { onSelect(choice) }
                        .semantics { contentDescription = label },
                    contentAlignment = Alignment.Center,
                ) {
                    val tint = if (choice == ThemeChoice.NEUTRAL) Color.White else Color.Black.copy(alpha = 0.7f)
                    when {
                        isSelected -> Icon(Icons.Default.Check, null, tint = tint, modifier = Modifier.size(20.dp))
                        choice == ThemeChoice.SYSTEM -> Icon(Icons.Default.AutoAwesome, null, tint = tint, modifier = Modifier.size(18.dp))
                    }
                }
            }
        }
    }
}

fun isBatteryExempt(context: android.content.Context): Boolean =
    context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName)

/** Sideloaded, so the direct exemption request is fine (no Play policy applies). */
fun requestBatteryExemption(context: android.content.Context) {
    val direct = Intent(AndroidSettings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}"))
    runCatching { context.startActivity(direct) }.onFailure {
        runCatching { context.startActivity(Intent(AndroidSettings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
    }
}
