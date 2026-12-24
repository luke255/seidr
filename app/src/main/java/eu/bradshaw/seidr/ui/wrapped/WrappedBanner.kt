package eu.bradshaw.seidr.ui.wrapped

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import eu.bradshaw.seidr.R
import eu.bradshaw.seidr.data.Wrapped
import eu.bradshaw.seidr.ui.focusRing
import eu.bradshaw.seidr.ui.keys
import eu.bradshaw.seidr.ui.rememberedFocus

/** Home's invitation to a year not opened on this device yet. The whole card is the button. */
@Composable
fun WrappedBanner(wrapped: Wrapped, onClick: () -> Unit) {
    val shape = RoundedCornerShape(20.dp)
    val look = WrappedYear.of(wrapped.year)
    CompositionLocalProvider(LocalWrappedYear provides look) { Box(
        Modifier.padding(horizontal = 16.dp, vertical = 12.dp).widthIn(max = 560.dp).fillMaxWidth()
            .focusRing(shape).clip(shape).rememberedFocus()
            // The ring says it's focused; the ripple's wash would only grey the card.
            .clickable(null, if (LocalInputModeManager.current.keys) null else ripple(), role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        WrappedBackdrop(WrappedScene.CROSSED, Modifier.matchParentSize().graphicsLayer(), confetti = 12, seconds = rememberWrappedClock())
        Column(Modifier.padding(horizontal = 56.dp, vertical = 26.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(wrapped.name, color = look.lettering[0], fontSize = 28.sp, lineHeight = 32.sp, fontWeight = FontWeight.Black, textAlign = TextAlign.Center)
            Text(stringResource(R.string.wrapped_year_in_music), Modifier.padding(top = 4.dp, bottom = 14.dp), color = WrappedColours.Cream, fontSize = 15.sp, textAlign = TextAlign.Center)
            Text(stringResource(R.string.wrapped_go), Modifier.background(look.loud, CircleShape).padding(horizontal = 22.dp, vertical = 9.dp),
                color = look.ink, fontSize = 15.sp, fontWeight = FontWeight.Bold)
        }
    } }
}
