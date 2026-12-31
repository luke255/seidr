package eu.bradshaw.seidr.ui.components

import android.content.ActivityNotFoundException
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.SaveAlt
import androidx.compose.material.icons.outlined.SettingsBackupRestore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import eu.bradshaw.seidr.R
import eu.bradshaw.seidr.data.SettingsBackup
import eu.bradshaw.seidr.data.upTo
import eu.bradshaw.seidr.ui.LocalActions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** Back up settings and Restore settings, through the system's file picker. Not on TVs, which seldom have one. */
@Composable
fun SettingsBackupItems() {
    val actions = LocalActions.current
    val graph = actions.graph
    val context = LocalContext.current
    var found by remember { mutableStateOf<SettingsBackup?>(null) }
    val saved = stringResource(R.string.backup_saved)
    val failed = stringResource(R.string.backup_failed)
    val restored = stringResource(R.string.backup_restored)
    val unreadable = stringResource(R.string.backup_unreadable)

    // In the app's own scope: the file is written whole even if this screen goes.
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) graph.scope.launch(Dispatchers.Main) {
            actions.toast(try {
                val text = graph.settingsFile.make() ?: throw IOException("nobody's")
                withContext(Dispatchers.IO) { context.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(text.toByteArray()) } }
                saved
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("SettingsBackup", "can't write it: $e")
                failed
            })
        }
    }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) graph.scope.launch(Dispatchers.Main) {
            found = withContext(Dispatchers.IO) {
                runCatching { context.contentResolver.openInputStream(uri)!!.use { it.upTo(SettingsBackup.MAX_FILE + 1) } }
                    .onFailure { Log.w("SettingsBackup", "can't read it: $it") }
                    .getOrNull()?.takeIf { it.size <= SettingsBackup.MAX_FILE }?.let { SettingsBackup.read(it.decodeToString()) }
            }
            if (found == null) actions.toast(unreadable)
        }
    }
    CardItem(Icons.Outlined.SaveAlt, stringResource(R.string.backup_save), stringResource(R.string.backup_save_hint)) {
        try { save.launch("seidr-settings-${LocalDate.now()}.json") } catch (_: ActivityNotFoundException) { actions.toast(failed) }
    }
    CardDivider()
    CardItem(Icons.Outlined.SettingsBackupRestore, stringResource(R.string.backup_restore), stringResource(R.string.backup_restore_hint)) {
        // Not every file app knows what a .json is.
        try { open.launch(arrayOf("application/json", "*/*")) } catch (_: ActivityNotFoundException) { actions.toast(unreadable) }
    }
    found?.let { b ->
        val day = remember(b) { DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG).format(Instant.ofEpochMilli(b.at).atZone(ZoneId.systemDefault())) }
        AlertDialog(
            onDismissRequest = { found = null },
            title = { Text(stringResource(R.string.backup_ask)) },
            text = { Text(stringResource(R.string.backup_ask_text, day)) },
            confirmButton = {
                TextButton({
                    found = null
                    graph.scope.launch(Dispatchers.Main) { graph.settingsFile.restore(b); actions.toast(restored) }
                }) { Text(stringResource(R.string.smart_restore)) }
            },
            dismissButton = { TextButton({ found = null }) { Text(stringResource(R.string.common_cancel)) } },
        )
    }
}
