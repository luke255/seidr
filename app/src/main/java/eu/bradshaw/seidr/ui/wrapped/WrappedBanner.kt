package eu.bradshaw.seidr.ui.wrapped

import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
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
import eu.bradshaw.seidr.ui.CardPadding
import eu.bradshaw.seidr.ui.focusRing
import eu.bradshaw.seidr.ui.keys
import eu.bradshaw.seidr.ui.rememberedFocus

/** Home's invitation to a year whose story hasn't played yet, among the cards of its Featured section. The whole card is the button. */
@Composable
fun WrappedBanner(wrapped: Wrapped, modifier: Modifier, onHold: (() -> Unit)?, onClick: () -> Unit) {
    val shape = RoundedCornerShape(20.dp)
    val look = WrappedYear.of(wrapped.year)
    CompositionLocalProvider(LocalWrappedYear provides look) { Box(
        modifier.padding(CardPadding).width(300.dp).height(172.dp)
            .focusRing(shape).clip(shape).rememberedFocus()
            // The ring says it's focused; the ripple's wash would only grey the card.
            .combinedClickable(null, if (LocalInputModeManager.current.keys) null else ripple(), role = Role.Button,
                onLongClickLabel = stringResource(R.string.featured_hide), onLongClick = onHold, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        WrappedBackdrop(WrappedScene.CROSSED, Modifier.matchParentSize().graphicsLayer(), confetti = 12, seconds = rememberWrappedClock())
        Column(Modifier.padding(horizontal = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(wrapped.name, color = look.lettering[0], fontSize = 28.sp, lineHeight = 32.sp, fontWeight = FontWeight.Black, textAlign = TextAlign.Center)
            Text(stringResource(R.string.wrapped_year_in_music), Modifier.padding(top = 4.dp, bottom = 14.dp), color = WrappedColours.Cream, fontSize = 15.sp, textAlign = TextAlign.Center)
            Text(stringResource(R.string.wrapped_go), Modifier.background(look.loud, CircleShape).padding(horizontal = 22.dp, vertical = 9.dp),
                color = look.ink, fontSize = 15.sp, fontWeight = FontWeight.Bold)
        }
    } }
}
