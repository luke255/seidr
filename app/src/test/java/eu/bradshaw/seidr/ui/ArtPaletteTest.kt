package eu.bradshaw.seidr.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import eu.bradshaw.seidr.ui.theme.ArtColours
import eu.bradshaw.seidr.ui.theme.argbToLch
import eu.bradshaw.seidr.ui.theme.artScheme
import eu.bradshaw.seidr.ui.theme.extractArtColours
import eu.bradshaw.seidr.ui.theme.monochromeArtScheme
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class ArtPaletteTest {
    private fun art(vararg parts: Pair<Int, Long>): IntArray =
        parts.flatMap { (n, argb) -> List(n) { argb.toInt() } }.toIntArray()

    /** A 112px square: [inside] for a centred disc of [radius], [outside] round it. */
    private fun disc(radius: Int, inside: Long, outside: Long): IntArray = IntArray(112 * 112) { i ->
        val dx = i % 112 - 56; val dy = i / 112 - 56
        (if (dx * dx + dy * dy <= radius * radius) inside else outside).toInt()
    }

    private fun hueOf(argb: Long) = argbToLch(argb.toInt()).third
    private fun hueDistance(a: Double, b: Double) = abs(((a - b) % 360 + 540) % 360 - 180)

    private fun contrast(a: Color, b: Color): Double {
        val (hi, lo) = listOf(a.luminance(), b.luminance()).sortedDescending()
        return (hi + 0.05) / (lo + 0.05)
    }

    @Test fun monochromeArtKeepsAppTheme() {
        assertNull(extractArtColours(art(500 to 0xFF000000, 400 to 0xFFFFFFFF, 100 to 0xFF808080)))
        // Specks of different colours aren't a deliberate splash.
        assertNull(extractArtColours(art(990 to 0xFF202020, 5 to 0xFFFF0000, 5 to 0xFF2060FF)))
        assertNull(extractArtColours(IntArray(0)))
    }

    @Test fun dominantHueWins() {
        val blue = 0xFF1E4FA0
        val c = extractArtColours(art(700 to blue, 280 to 0xFF101010, 20 to 0xFFFFD000))!!
        assertTrue(hueDistance(c.washHue, hueOf(blue)) < 3)
        assertTrue(hueDistance(c.accentHue, hueOf(blue)) < 3)
    }

    @Test fun vividColourBeatsSlightlyLargerMutedOne() {
        // Background follows the larger muted area; the accent takes the vivid one.
        val brown = 0xFF5A4636
        val red = 0xFFE8202A
        val c = extractArtColours(art(520 to brown, 480 to red))!!
        assertTrue(hueDistance(c.washHue, hueOf(brown)) < 3)
        assertTrue(hueDistance(c.accentHue, hueOf(red)) < 3)
    }

    @Test fun oneVividColourOnNeutralArtIsASplash() {
        // Riot!: black and white, with an orange title.
        val orange = 0xFFF06A1E
        val c = extractArtColours(art(600 to 0xFFF4F4F2, 370 to 0xFF141414, 30 to orange))!!
        assertTrue(c.splash)
        assertTrue(hueDistance(c.accentHue, hueOf(orange)) < 3)
        assertTrue(c.washChroma < 3)
        // Hazy Eyes: a big red umbrella over muted skin and dark hair.
        val red = 0xFFD8202A
        val hazy = extractArtColours(art(230 to red, 300 to 0xFF7A6A64, 470 to 0xFF2A2C34))!!
        assertTrue(hazy.splash)
        assertTrue(hueDistance(hazy.accentHue, hueOf(red)) < 3)
    }

    @Test fun fineColourOnBlackAndWhiteIsASplash() {
        // Adele 21: a thin olive "21" on a black-and-white photo, 0.1% of the art.
        val olive = 0xFF9AA040
        val c = extractArtColours(art(6000 to 0xFF101010, 3990 to 0xFFE0E0E0, 10 to olive))!!
        assertTrue(c.splash)
        assertTrue(hueDistance(c.accentHue, hueOf(olive)) < 3)
        // Two fine colours aren't one deliberate one.
        assertNull(extractArtColours(art(6000 to 0xFF101010, 3980 to 0xFFE0E0E0, 10 to olive, 10 to 0xFF3060FF)))
        // Grey art with a little colour all over isn't black and white.
        assertNull(extractArtColours(art(9590 to 0xFF101010, 400 to 0xFF4A3A2A, 10 to olive)))
        // The fine sample is what finds it: blurred to grey at 112px, still olive at 224px.
        val blurred = art(6000 to 0xFF101010, 4000 to 0xFFE0E0E0)
        assertNull(extractArtColours(blurred))
        assertTrue(extractArtColours(blurred, art(6000 to 0xFF101010, 3990 to 0xFFE0E0E0, 10 to olive))!!.splash)
    }

    @Test fun notSplashes() {
        // Two vivid colours.
        assertFalse(extractArtColours(art(900 to 0xFF808080, 50 to 0xFFE8202A, 50 to 0xFF2050F0))!!.splash)
        // Mostly vivid.
        assertFalse(extractArtColours(art(500 to 0xFFF0C020, 500 to 0xFFF4F4F2))!!.splash)
        // Muted colour all over (Fallen): the colour is the theme, not a splash.
        assertFalse(extractArtColours(art(700 to 0xFF2A3A5A, 300 to 0xFF101010, 3 to 0xFF3060FF))!!.splash)
        // Neutral with lots of a second, softer colour.
        assertFalse(extractArtColours(art(800 to 0xFF808080, 50 to 0xFFE8202A, 150 to 0xFF4A6A9A))!!.splash)
    }

    @Test fun smallVividColourOnOneColourArtBecomesTheAccent() {
        // Morning View: hazy blue sea and sky, a tiny red-orange "incubus".
        val blue = 0xFF6F7FA0
        val red = 0xFFD0502A
        val c = extractArtColours(art(700 to blue, 296 to 0xFF202428, 4 to red))!!
        assertFalse(c.splash)
        assertTrue(hueDistance(c.washHue, hueOf(blue)) < 3)
        assertTrue(hueDistance(c.accentHue, hueOf(red)) < 3)
        // Two different small colours aren't one deliberate splash.
        val two = extractArtColours(art(700 to blue, 292 to 0xFF202428, 4 to red, 4 to 0xFF30C040))!!
        assertTrue(hueDistance(two.accentHue, hueOf(blue)) < 3)
        // Nor is a colour that's no more vivid than the art.
        val dull = extractArtColours(art(700 to 0xFF3060D0, 296 to 0xFF202428, 4 to red))!!
        assertTrue(hueDistance(dull.accentHue, hueOf(0xFF3060D0)) < 3)
    }

    @Test fun splashSchemeIsNeutralWithColourfulControls() {
        val orange = argbToLch(0xFFF06A1E.toInt())
        val (cs, wash) = artScheme(ArtColours(orange.third, orange.second, 90.0, 2.0, 30.0, splash = true))
        assertTrue(argbToLch(wash.toArgbInt()).second < 7)
        assertTrue(argbToLch(cs.background.toArgbInt()).second < 5)
        assertTrue(hueDistance(argbToLch(cs.primary.toArgbInt()).third, orange.third) < 10)
        assertTrue(argbToLch(cs.primary.toArgbInt()).second > 50)
    }

    @Test fun monochromeSchemeIsGreyAndReadable() {
        val (cs, wash) = monochromeArtScheme
        for (c in listOf(cs.primary, cs.background, cs.onSurface, cs.onSurfaceVariant, cs.secondaryContainer, wash)) {
            assertTrue(argbToLch(c.toArgbInt()).second < 1)
        }
        assertTrue(contrast(cs.primary, cs.background) >= 4.5)
        assertTrue(contrast(cs.onPrimary, cs.primary) >= 4.5)
        assertTrue(contrast(cs.onBackground, wash) >= 4.5)
        // Shuffle/repeat on (primary) must look different from off (onSurfaceVariant).
        assertTrue(contrast(cs.primary, cs.onSurfaceVariant) >= 1.4)
    }

    @Test fun darkArtGivesDarkerWash() {
        val dark = extractArtColours(art(1000 to 0xFF101A40))!!
        val light = extractArtColours(art(1000 to 0xFF8FB0FF))!!
        assertTrue(dark.washTone < light.washTone)
        // As dark as the art, down to the page's own background (6), which the wash fades into.
        assertTrue(dark.washTone < 20 && dark.washTone >= 6.0 && light.washTone in 6.0..32.0)
        val darkest = extractArtColours(art(950 to 0xFF000000, 50 to 0xFFFF9A1E))!!
        assertTrue(abs(darkest.washTone - 6.0) < 0.01)
    }

    @Test fun artSchemesStayReadable() {
        for (hue in 0 until 360 step 15) for (chroma in listOf(10.0, 30.0, 60.0, 120.0)) for (tone in listOf(6.0, 12.0, 20.0, 32.0))
        for (splash in listOf(false, true)) {
            val (cs, wash) = artScheme(ArtColours(hue.toDouble(), chroma, (hue + 90.0) % 360, chroma, tone, splash))
            val tag = "hue $hue chroma $chroma tone $tone splash $splash"
            assertTrue("$tag primary on background", contrast(cs.primary, cs.background) >= 4.5)
            assertTrue("$tag onPrimary on primary", contrast(cs.onPrimary, cs.primary) >= 4.5)
            assertTrue("$tag text on wash", contrast(cs.onBackground, wash) >= 4.5)
            assertTrue("$tag icons in primary on wash", contrast(cs.primary, wash) >= 3.0)
        }
    }

    @Test fun twoColourArtUsesBoth() {
        // Forza Horizon 4: big pink lettering and big yellow lettering on black.
        val pink = 0xFFF0148C; val yellow = 0xFFFFC21A
        val c = extractArtColours(art(420 to pink, 220 to yellow, 360 to 0xFF050505))!!
        assertTrue(hueDistance(c.washHue, hueOf(pink)) < 5)
        assertTrue(hueDistance(c.accentHue, hueOf(yellow)) < 5)
        // A tiny second colour isn't enough (even a vivid one needs 5%): the accent stays the background's own.
        val one = extractArtColours(art(620 to pink, 30 to yellow, 350 to 0xFF050505))!!
        assertTrue(hueDistance(one.accentHue, hueOf(yellow)) > 30)
    }

    @Test fun groundRoundTheSubjectIsTheBackground() {
        // Luvstruck: a red heart a little bigger than the muted blue sky round it.
        val c = extractArtColours(disc(46, 0xFFC8201E, 0xFF35507A))!!
        assertTrue(hueDistance(c.washHue, hueOf(0xFF35507A)) < 20)
        assertTrue(hueDistance(c.accentHue, hueOf(0xFFC8201E)) < 20)
        // Two vivid colours picked: the one round the border swaps to the background.
        val two = extractArtColours(disc(46, 0xFFFF8A1E, 0xFF2EA84A))!!
        assertTrue(hueDistance(two.washHue, hueOf(0xFF2EA84A)) < 20)
        assertTrue(hueDistance(two.accentHue, hueOf(0xFFFF8A1E)) < 20)
    }

    @Test fun bigMutedColourIsTheBackground() {
        // Ashes of the Wake: vivid red, nearly as much dull dark green, black.
        val red = 0xFFB4281E; val green = 0xFF2E4A3A
        val c = extractArtColours(art(450 to red, 400 to green, 150 to 0xFF050505))!!
        assertTrue(hueDistance(c.washHue, hueOf(green)) < 20)
        assertTrue(hueDistance(c.accentHue, hueOf(red)) < 20)
    }

    @Test fun vividTitleNearInHueIsTheAccent() {
        // Toxicity: a sandy sky and a small, much more vivid red title.
        val sand = 0xFF9A8460; val red = 0xFFE0281E
        val c = extractArtColours(art(900 to sand, 30 to red, 70 to 0xFF101010))!!
        assertTrue(hueDistance(c.washHue, hueOf(sand)) < 15)
        assertTrue(hueDistance(c.accentHue, hueOf(red)) < 15)
    }

    @Test fun facesDontTakeBothColours() {
        // Step One: faces on white, with pink and blue banners and shirts.
        val skin = 0xFFE0B08C; val pink = 0xFFC8508A; val blue = 0xFF5070C0
        val c = extractArtColours(art(300 to skin, 90 to pink, 80 to blue, 530 to 0xFFF4F4F4))!!
        val hues = listOf(c.washHue, c.accentHue)
        assertTrue(hues.any { hueDistance(it, hueOf(pink)) < 20 } && hues.any { hueDistance(it, hueOf(blue)) < 20 })
        // Sepia faces with nothing else: still skin.
        val sepia = extractArtColours(art(500 to skin, 100 to 0xFFC8A060, 400 to 0xFFF4F4F4))!!
        assertTrue(hueDistance(sepia.washHue, hueOf(skin)) < 30)
    }

    @Test fun smallVividSecondColourIsTheAccent() {
        // Ecuador: orange bubbles, 7% of a blue cover.
        val c = extractArtColours(art(930 to 0xFF4A86C8, 70 to 0xFFFF6A10))!!
        assertTrue(hueDistance(c.washHue, hueOf(0xFF4A86C8)) < 20)
        assertTrue(hueDistance(c.accentHue, hueOf(0xFFFF6A10)) < 20)
    }

    @Test fun vividForegroundIsTheAccent() {
        // A Death-Grip on Yesterday: fire on dark, dull water of the same orange family.
        val water = 0xFF3A2E1C; val fire = 0xFFFF9A1E
        val c = extractArtColours(art(850 to water, 80 to fire, 70 to 0xFF0A0A0A))!!
        val dull = extractArtColours(art(850 to water, 150 to 0xFF0A0A0A))!!
        assertTrue(c.accentChroma > dull.accentChroma * 1.5)
        assertTrue(c.washChroma < c.accentChroma)
    }

    @Test fun twoMutedColoursUseBoth() {
        // Wicked: pale pink blossom on an olive-to-green sky, with skin tones and grey cloud.
        val pink = 0xFFB5787C; val olive = 0xFF5C5A2E; val green = 0xFF3E5A32
        val skin = 0xFFC09A80; val cloud = 0xFF6A6866
        val c = extractArtColours(art(110 to pink, 260 to olive, 230 to green, 150 to skin, 250 to cloud))!!
        assertTrue(hueDistance(c.accentHue, hueOf(pink)) < 5)
        assertTrue(hueDistance(c.washHue, hueOf(green)) < 5)
        // Only Revolutions: of two other colours about as big, the softer one, even if it's a shade smaller.
        val red = 0xFFA8383A; val violet = 0xFF4E4A80
        val flags = extractArtColours(art(83 to red, 82 to violet, 180 to green, 655 to 0xFFD8D8D8))!!
        assertTrue(hueDistance(flags.accentHue, hueOf(violet)) < 5)
        // Too little pink, or a vivid cover: as before.
        val less = extractArtColours(art(40 to pink, 260 to olive, 230 to green, 470 to cloud))!!
        assertTrue(hueDistance(less.accentHue, hueOf(pink)) > 60)
        val vivid = extractArtColours(art(110 to pink, 640 to 0xFF1E8A2E, 250 to cloud))!!
        assertTrue(hueDistance(vivid.accentHue, hueOf(pink)) > 60)
    }

    @Test fun redArtGetsRedNotSalmon() {
        // Red peaks near tone 53. Over a dark wash it may go that deep; over the lightest it stays at 65.
        fun tone(hue: Double, washTone: Double, splash: Boolean = false) =
            argbToLch(artScheme(ArtColours(hue, 80.0, hue, 40.0, washTone, splash)).scheme.primary.toArgbInt()).first
        assertTrue(tone(40.0, 20.0) < 60)
        assertTrue(tone(40.0, 20.0, splash = true) < 60)
        assertTrue(tone(40.0, 32.0) >= 62)
        // Other hues are as before.
        assertTrue(abs(tone(250.0, 20.0) - tone(250.0, 32.0)) < 1)
    }

    @Test fun mutedArtGetsMutedAccent() {
        val muted = artScheme(ArtColours(60.0, 15.0, 60.0, 15.0, 26.0)).scheme.primary
        val vivid = artScheme(ArtColours(60.0, 80.0, 60.0, 80.0, 26.0)).scheme.primary
        assertTrue(argbToLch(muted.toArgbInt()).second < argbToLch(vivid.toArgbInt()).second)
    }

    private fun Color.toArgbInt(): Int =
        (0xFF shl 24) or ((red * 255 + 0.5).toInt() shl 16) or ((green * 255 + 0.5).toInt() shl 8) or (blue * 255 + 0.5).toInt()
}
