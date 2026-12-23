package eu.bradshaw.seidr.ui.components

import android.content.ActivityNotFoundException
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.bradshaw.seidr.data.upTo
import eu.bradshaw.seidr.Graph
import eu.bradshaw.seidr.R
import eu.bradshaw.seidr.data.ClientCert
import eu.bradshaw.seidr.ui.selectToEdit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A certificate file read in, waiting for its password. */
private class Picked(val bytes: ByteArray, val name: String?)

/**
 * Importing a client certificate from a .p12 file (`ClientCert.import`): the
 * system file picker, then a password dialog. Returns what starts it.
 */
@Composable
fun rememberCertImport(graph: Graph): () -> Unit {
    val context = LocalContext.current
    var picked by remember { mutableStateOf<Picked?>(null) }
    val unreadable = stringResource(R.string.cert_error_unreadable)
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        uri ?: return@rememberLauncherForActivityResult
        picked = runCatching { read(context, uri) }
            .onFailure { Log.w("CertImport", "can't read $uri: $it") }
            .getOrNull()
        if (picked == null) Toast.makeText(context, unreadable, Toast.LENGTH_LONG).show()
    }
    picked?.let { PasswordDialog(graph.clientCert, it) { picked = null } }
    return {
        // Downloads often labels a .p12 as anything, hence */* too.
        try { launcher.launch(arrayOf("application/x-pkcs12", "*/*")) }
        catch (_: ActivityNotFoundException) { Toast.makeText(context, unreadable, Toast.LENGTH_LONG).show() }
    }
}

private fun read(context: android.content.Context, uri: Uri): Picked {
    val resolver = context.contentResolver
    val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
        if (it.moveToFirst()) it.getString(0) else null
    }
    val bytes = resolver.openInputStream(uri)!!.use { input ->
        val buf = input.upTo(ClientCert.MAX_FILE + 1)
        require(buf.size <= ClientCert.MAX_FILE) { "too big" }
        buf
    }
    return Picked(bytes, name)
}

@Composable
private fun PasswordDialog(cert: ClientCert, file: Picked, onDone: () -> Unit) {
    val context = LocalContext.current
    val res = LocalResources.current
    val scope = rememberCoroutineScope()
    var password by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val wrong = stringResource(R.string.cert_error_password)
    val noKey = stringResource(R.string.cert_error_no_key)
    val unreadable = stringResource(R.string.cert_error_unreadable)

    AlertDialog(
        onDismissRequest = { if (!busy) onDone() },
        title = { Text(stringResource(R.string.cert_password_title)) },
        text = {
            Column {
                Text(stringResource(R.string.cert_password_message, file.name ?: ".p12"),
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 8.dp))
                OutlinedTextField(password, { password = it; error = null },
                    label = { Text(stringResource(R.string.cert_password)) }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    isError = error != null,
                    modifier = Modifier.fillMaxWidth().selectToEdit())
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 8.dp)) }
            }
        },
        confirmButton = {
            // An empty password is allowed: some files have none.
            TextButton(enabled = !busy, onClick = {
                busy = true; error = null
                scope.launch {
                    val result = withContext(Dispatchers.Default) { cert.import(file.bytes, password, file.name) }
                    busy = false
                    when (result) {
                        is ClientCert.Import.Done -> {
                            Toast.makeText(context, res.getString(R.string.cert_imported, result.label), Toast.LENGTH_LONG).show()
                            onDone()
                        }
                        ClientCert.Import.WrongPassword -> error = wrong
                        ClientCert.Import.NoKey -> error = noKey
                        ClientCert.Import.Unreadable -> error = unreadable
                    }
                }
            }) {
                if (busy) CircularProgressIndicator(Modifier.padding(2.dp), strokeWidth = 2.dp) else Text(stringResource(R.string.cert_import))
            }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onDone) { Text(stringResource(R.string.common_cancel)) } },
    )
}

/**
 * Asked for a certificate where the system picker can't help (`ClientCert.offer`):
 * installing certificates is blocked here, or the picker came back empty.
 */
@Composable
fun CertOffer(graph: Graph) {
    val cert = graph.clientCert
    val offer by cert.offer.collectAsStateWithLifecycle()
    val import = rememberCertImport(graph)
    if (!offer) return
    AlertDialog(
        onDismissRequest = cert::dismissOffer,
        title = { Text(stringResource(R.string.cert_offer_title)) },
        text = { Text(stringResource(R.string.cert_offer_text)) },
        confirmButton = { TextButton(onClick = { cert.dismissOffer(); import() }) { Text(stringResource(R.string.cert_offer_choose)) } },
        dismissButton = { TextButton(onClick = cert::dismissOffer) { Text(stringResource(R.string.vis_not_now)) } },
    )
}

/**
 * A `seidr-cert:` link offered a certificate (`ClientCert.linked`). Any web page
 * can fire one, so nothing changes until the user says to use it.
 */
@Composable
fun CertLinkDialog(graph: Graph) {
    val cert = graph.clientCert
    val linked = cert.linked.collectAsStateWithLifecycle().value ?: return
    val server = graph.settings.server.collectAsStateWithLifecycle().value
    val context = LocalContext.current
    val res = LocalResources.current
    val scope = rememberCoroutineScope()
    var busy by remember(linked) { mutableStateOf(false) }
    val host = server?.url?.let { runCatching { Uri.parse(it).host }.getOrNull() }
    AlertDialog(
        onDismissRequest = { if (!busy) cert.dismissLink() },
        title = { Text(stringResource(R.string.cert_link_title)) },
        text = {
            Text(if (host != null) stringResource(R.string.cert_link_text, linked.label, host)
                else stringResource(R.string.cert_link_text_signed_out, linked.label))
        },
        confirmButton = {
            TextButton(enabled = !busy, onClick = {
                busy = true
                scope.launch {
                    val result = withContext(Dispatchers.Default) { cert.import(linked.bytes, linked.password, null) }
                    val message = when (result) {
                        is ClientCert.Import.Done -> res.getString(R.string.cert_imported, result.label)
                        else -> res.getString(R.string.cert_error_unreadable)
                    }
                    Toast.makeText(context, message, Toast.LENGTH_LONG).show()
                }
            }) {
                if (busy) CircularProgressIndicator(Modifier.padding(2.dp), strokeWidth = 2.dp) else Text(stringResource(R.string.cert_link_use))
            }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = cert::dismissLink) { Text(stringResource(R.string.common_cancel)) } },
    )
}
