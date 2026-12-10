package eu.bradshaw.seidr.ui.components

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** A shared picture's pixels to each of its card's own dp. */
private const val SHARE_SCALE = 3

/** Where someone sent a picture can find the app. */
const val SITE = "seidr.bradshaw.eu"

/**
 * A card that is also a picture to share: laid out at a fixed [width] x [height]
 * (its own dp) and scaled to fit [modifier]'s size, so it looks the same on every
 * screen, and recorded into [layer] at full size whatever size it shows at.
 */
@Composable
fun PictureCard(width: Int, height: Int, layer: GraphicsLayer, shape: Shape, modifier: Modifier, content: @Composable BoxScope.() -> Unit) {
    BoxWithConstraints(
        modifier.clip(shape).drawWithContent {
            // Before recording: in there, `size` is the picture's.
            val sx = width * SHARE_SCALE / size.width
            val sy = height * SHARE_SCALE / size.height
            layer.record(IntSize(width * SHARE_SCALE, height * SHARE_SCALE)) {
                scale(sx, sy, Offset.Zero) { this@drawWithContent.drawContent() }
            }
            drawContent()
        },
    ) {
        val scaled = Density(constraints.maxWidth / width.toFloat(), fontScale = 1f)
        CompositionLocalProvider(LocalDensity provides scaled) {
            Box(Modifier.size(width.dp, height.dp), content = content)
        }
    }
}

/** Offers the picture recorded in [layer] to Android's share sheet as [name].png. Throws if it can't be drawn or saved. */
suspend fun sharePicture(context: Context, layer: GraphicsLayer, name: String) {
    val drawn = layer.toImageBitmap().asAndroidBitmap()
    val file = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, "pictures").apply { mkdirs() }
        // Only the latest is needed: the share sheet has it by the time another is made.
        dir.listFiles()?.forEach { it.delete() }
        dir.resolve("${name.replace(Regex("[^\\p{L}\\p{N} ._-]"), "").trim().take(80).ifEmpty { "Seidr" }}.png").also { f ->
            // It may be a hardware bitmap, which can't always be written out.
            val bitmap = drawn.copy(Bitmap.Config.ARGB_8888, false) ?: error("no picture")
            f.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }
    val uri = FileProvider.getUriForFile(context, context.packageName + ".files", file)
    val send = Intent(Intent.ACTION_SEND).setType("image/png").putExtra(Intent.EXTRA_STREAM, uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    // The share sheet's preview reads the picture from here.
    send.clipData = ClipData.newRawUri(null, uri)
    context.startActivity(Intent.createChooser(send, null))
}
