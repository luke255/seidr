package eu.bradshaw.seidr.ui.accounts

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import eu.bradshaw.seidr.CoverArt
import eu.bradshaw.seidr.ui.components.CoverImage
import eu.bradshaw.seidr.Graph
import eu.bradshaw.seidr.data.Profile
import eu.bradshaw.seidr.ui.theme.ThemeChoice
import eu.bradshaw.seidr.ui.theme.colorSchemeFor

/** Colours told apart at a glance, for accounts whose own theme isn't one. */
private val INITIALS = listOf(ThemeChoice.RED, ThemeChoice.AMBER, ThemeChoice.EMERALD, ThemeChoice.SKY, ThemeChoice.VIOLET, ThemeChoice.PINK, ThemeChoice.TEAL, ThemeChoice.ORANGE)

/** The colour [p] is drawn in: the theme they chose, else one for their place among this device's accounts, so no two match. */
private fun avatarChoice(graph: Graph, p: Profile): ThemeChoice =
    ThemeChoice.fromKey(graph.settings.themeOf(p)).takeIf { it.hue != null }
        ?: INITIALS[graph.settings.profiles.value.indexOfFirst { it.id == p.id }.coerceAtLeast(0) % INITIALS.size]

/** [p]'s picture, or their initial on their colour. Sized by [modifier]; says nothing to TalkBack (the name's beside it). */
@Composable
fun Avatar(graph: Graph, p: Profile?, modifier: Modifier = Modifier) {
    val files by graph.avatars.files.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val picture = p?.let { files[it.key] }
    BoxWithConstraints(modifier.clip(CircleShape).clearAndSetSemantics {}, contentAlignment = Alignment.Center) {
        val side = maxWidth
        if (picture != null) {
            val (file, version) = picture
            AsyncImage(
                remember(file, version) { ImageRequest.Builder(context).data(file).memoryCacheKey("${file.path}:$version").build() },
                null, Modifier.matchParentSize(), contentScale = ContentScale.Crop,
            )
        } else {
            Initial(p?.name, p?.let { avatarChoice(graph, it) } ?: ThemeChoice.RED, side)
        }
    }
}

/** Anyone on the server, by [username]: their picture, or their initial on the colour they chose. Says nothing to TalkBack, as [Avatar]. */
@Composable
fun UserAvatar(graph: Graph, username: String, modifier: Modifier = Modifier) {
    val faces by graph.avatars.faces.collectAsStateWithLifecycle()
    val key = username.trim().lowercase()
    val face = faces[key]
    BoxWithConstraints(modifier.clip(CircleShape).clearAndSetSemantics {}, contentAlignment = Alignment.Center) {
        // Under the picture too, so there's a face while it loads, or if it can't.
        Initial(username, ThemeChoice.fromKey(face?.theme ?: "").takeIf { it.hue != null } ?: INITIALS[Math.floorMod(key.hashCode(), INITIALS.size)], maxWidth)
        face?.cover?.let { CoverImage(CoverArt(it, 300), Modifier.matchParentSize()) }
    }
}

@Composable
private fun BoxScope.Initial(name: String?, choice: ThemeChoice, side: Dp) {
    val context = LocalContext.current
    val scheme = remember(choice, context) { colorSchemeFor(choice, context) }
    Box(Modifier.matchParentSize().background(scheme.primary), contentAlignment = Alignment.Center) {
        val size = with(LocalDensity.current) { (side * 0.44f).toSp() }
        Text(name?.trim()?.firstOrNull()?.uppercase() ?: "?", color = scheme.onPrimary, fontSize = size, lineHeight = size, fontWeight = FontWeight.Bold)
    }
}
