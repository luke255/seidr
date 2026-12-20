package eu.bradshaw.seidr.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * The colours picked from a piece of album art. [wash] is the art's dominant
 * colour, for the background; [accent] is the best accent (Material's "Score":
 * mostly how much of the art a hue covers, a little for how vivid it is).
 * Both come from the art, and usually share a hue.
 *
 * [splash] art is neutral apart from one deliberate vivid colour (Riot!'s
 * orange title, the umbrella on Hazy Eyes): the accent is that colour and the
 * wash is the art's near-grey.
 */
data class ArtColours(
    val accentHue: Double,
    val accentChroma: Double,
    val washHue: Double,
    val washChroma: Double,
    /** Tone of the background wash: as dark as the art, down to the page's own (6); at most 32 so text stays readable. */
    val washTone: Double,
    val splash: Boolean = false,
)

/** A colour scheme built from album art plus the background wash colour. */
data class ArtScheme(val scheme: ColorScheme, val wash: Color)

private const val BUCKETS = 36
private const val BUCKET_DEG = 360.0 / BUCKETS
/** The page background's tone (`vividDarkScheme`'s background): the wash's floor. */
private const val PAGE_TONE = 6.0
/** LCh chroma below this counts as grey (black, white, greys, near-greys). */
private const val GREY_CHROMA = 10.0
/** Art with less colourful area than this is treated as monochrome. */
private const val MIN_COLOURFUL = 0.05
/** A hue must cover at least this much of the art to be the accent. */
private const val MIN_ACCENT_SHARE = 0.01

// Splash detection. Tuned on real covers: Riot! (2.8% orange on black and
// white), Hazy Eyes (23% red over muted skin and hair) and Blood Sugar Sex
// Magik / Deftones (red roses) are splashes; Fallen (all muted blue) and
// Pablo Honey (half yellow) aren't.
/** Chroma of the splash colour itself. */
private const val VIVID_CHROMA = 40.0
/** Chroma below this is the neutral part of a splash cover. */
private const val MUTED_CHROMA = 20.0
private const val MIN_SPLASH_SHARE = 0.01
/** Share of the vivid pixels that must be the one splash hue. */
private const val SPLASH_PURITY = 0.75
private const val MIN_MUTED_SHARE = 0.6
/** Most other non-muted colour a splash cover may have. */
private const val MAX_OTHER_SHARE = 0.05
/** Degrees either side of the splash hue that still count as the splash. */
private const val SPLASH_SPREAD = 25.0

// Mono splash: a thin line of colour on black-and-white art, like Adele 21's
// "21" (0.09%) or the "Move Along" script. Only for art that's almost all
// grey, where any pure colour is deliberate; found 10 in 651 covers, no
// false hits. Runs on the 224px sample: at 112px the "21" blurs to grey.
private const val MONO_GREY_SHARE = 0.97
private const val MONO_SPLASH_CHROMA = 25.0
private const val MIN_MONO_SPLASH = 0.0005
private const val MONO_PURITY = 0.9

// Accent splash: a small vivid colour on art that's otherwise one colour, like
// the red "incubus" on Morning View's blue. The background keeps the art's
// colour; only the accent changes. Tuned on 651 covers (36 match, e.g.
// Rihanna, Foo Fighters, Moby's red titles, the Enter Shikari lion).
private const val ACCENT_SPLASH_CHROMA = 35.0
/** At least 0.2% of the art (Morning View's title is 0.3%) and at most 15%. */
private const val MIN_ACCENT_SPLASH = 0.002
private const val MAX_ACCENT_SPLASH = 0.15
/** How far from the background hue the splash must be. */
private const val ACCENT_SPLASH_FAR = 60.0
/** How much more vivid the splash must be than the background colour. */
/**
 * With one colour picked twice, a splash nearer in hue counts if it's this much more vivid
 * than the background and [NEAR_OVER_ACCENT] times the accent (Toxicity's red title).
 * Tuned on 1104 covers: 17 change, approved.
 */
private const val NEAR_SPLASH_FAR = 25.0
private const val NEAR_SPLASH_RATIO = 2.0
private const val NEAR_OVER_ACCENT = 1.3
private const val ACCENT_SPLASH_RATIO = 1.8
/** Most other colour (neither background nor splash) the art may have. */
private const val MAX_ACCENT_OTHER = 0.03

// Two-colour art: two big, distinct colours, like Forza Horizon 4's pink and yellow
// (too big for an accent splash). When the accent would be the background's own
// colour, the other one takes it. Tuned on 1104 covers: 60 change, all approved
// (Conspiracy of One, Hercules, Wheatus, Teenage Dream…).
/** How far in hue the second colour must be from the background's. */
private const val SECOND_FAR = 60.0
/** How much of the art the second colour must cover (with its neighbours). */
private const val MIN_SECOND_SHARE = 0.10
/** How vivid the second colour must be. */
private const val SECOND_CHROMA = 40.0
/** A smaller second colour still counts when it's this vivid (Ecuador's orange bubbles in blue). */
private const val VIVID_SECOND_SHARE = 0.05
private const val VIVID_SECOND_CHROMA = 60.0

// Vivid foreground: a dull ground with a vivid part of the same colour, like the fire
// on A Death-Grip on Yesterday's dark water. The bucket's mean is muddy; the accent
// takes the vivid part instead, the background keeps the dull one. Tuned on 1104
// covers: 93 change, all approved (St. Anger's fist, DMX, Toy Story, portraits' warmth).
/** How vivid a pixel must be to be the foreground. */
private const val FOREGROUND_CHROMA = 40.0
/** Degrees either side of the accent's hue that count as its colour. */
private const val FOREGROUND_SPREAD = 25.0
/** How much of the art the vivid part must cover. */
private const val MIN_FOREGROUND = 0.02
/** How much more vivid it must be than the colour's mean. */
private const val FOREGROUND_RATIO = 1.5

// Which colour is the background. With two far-apart colours picked, the one covering
// more of the border swaps to the background if it's at least half the size (Dimension's
// blue round its pink egg). With one colour picked twice, sitting in the middle, a big
// far-off colour mostly round the border takes the background (Luvstruck's blue sky round
// its red heart). Tuned on 1104 covers: 21 change, approved.
/** The border's width, as a fraction of the sample's width. */
private const val BORDER = 1.0 / 8
/** How much more of the border the accent must cover to swap places. */
private const val FLIP_EDGE = 1.2
/** And how big it must be, as a share of the background's size. */
private const val FLIP_SIZE = 0.5
/** The far-off colour's size, as a share of the subject's. */
private const val RIVAL_SIZE = 0.6
/** Border share of a colour's own pixels: a subject's at most, a ground's at least (an even spread is 0.44). */
private const val SUBJECT_EDGE = 0.25
private const val GROUND_EDGE = 0.5
/**
 * A far-off colour at least this big (share of the picked one's), too muted for an accent,
 * is the background when the accent is this much more vivid (Ashes of the Wake's dark
 * green over its red). Tuned on 1104 covers: 10 change, approved.
 */
private const val MUTED_SIZE = 0.8
private const val MUTED_RATIO = 1.5

// Skin: when faces take both picks, a second look leaves skin tones out and compares the
// colours left among themselves (Step One's pink and blue). Kept only if it finds a colour
// well away from skin, not hair or sepia paper. Tuned on 1104 covers: 13 change, approved.
private val SKIN_HUES = 25.0..85.0
private const val SKIN_CHROMA = 45.0
private val SKIN_TONES = 30.0..90.0
private val SKIN_NEIGHBOURS = 10.0..110.0
/** Enough other colour for a second look: of the whole cover, and of its colour. */
private const val MIN_NOT_SKIN = 0.10
private const val MIN_NOT_SKIN_PART = 0.3

// Muted pair: two soft colours, neither vivid enough for the rules above, so both picks
// are the same one (Wicked's pale pink blossom and green sky, both olive). The accent takes
// the other colour, its more vivid part, and the background leans away from it, to green
// rather than the olive between. Tuned on 1116 covers: 30 change, approved (Footloose,
// Purple Rain, Bluey…).
/** Degrees apart within which the two picks are the same colour. */
private const val PAIR_SAME = 25.0
/** Only for an accent duller than this: a vivid one is the art's own. */
private const val PAIR_MAX_CHROMA = 35.0
/** How far in hue the other colour must be, how much of the art it must cover, and its mean chroma. */
private const val PAIR_FAR = 75.0
private const val MIN_PAIR_SHARE = 0.06
private const val PAIR_CHROMA = 22.0
/**
 * The biggest other colour wins, but of two about as big, the softer: this much share per
 * unit of chroma. Only Revolutions goes periwinkle, like its sky, not red.
 */
private const val PAIR_SOFTER = 0.0002
/** How vivid a pixel must be for the accent, and degrees either side of its hue. */
private const val PAIR_VIVID = 25.0
private const val PAIR_SPREAD = 15.0
/** The background may lean this far in hue, to a colour at least this big (share of the biggest). */
private const val PAIR_LEAN = 30.0
private const val PAIR_LEAN_SIZE = 0.75

/**
 * Picks [ArtColours] from ARGB pixels of the cover at 112px, or null for
 * monochrome art, which goes grey. [finePixels] (the cover at 224px) is only
 * read for monochrome art, to find a thin line of colour that blurs away at
 * 112px; every other rule was tuned at 112px. [width]: the sample's, to find its border.
 */
fun extractArtColours(pixels: IntArray, finePixels: IntArray? = null, width: Int = 112): ArtColours? {
    val art = Lch.of(pixels, width) ?: return null
    // No lower than the page's background, which the wash fades down into.
    val washTone = (art.ls.sum() / art.n * 0.45).coerceIn(PAGE_TONE, 32.0)
    return splash(art.cs, art.hs, art.n, washTone)
        ?: dominant(art.ls, art.cs, art.hs, art.edge, art.n, washTone)?.let { mutedPair(art, it) ?: it }
        ?: (finePixels?.let { Lch.of(it, width * 2) } ?: art).let { monoSplash(it.cs, it.hs, it.n, washTone) }
}

/** LCh of the opaque pixels, and whether each is in the border; the first [n] entries are used. */
private class Lch(val ls: DoubleArray, val cs: DoubleArray, val hs: DoubleArray, val edge: BooleanArray, val n: Int) {
    companion object {
        fun of(pixels: IntArray, width: Int): Lch? {
            val ls = DoubleArray(pixels.size)
            val cs = DoubleArray(pixels.size)
            val hs = DoubleArray(pixels.size)
            val edge = BooleanArray(pixels.size)
            val w = width.coerceAtLeast(1)
            val height = pixels.size / w
            val ring = (w * BORDER).toInt().coerceAtLeast(1)
            var n = 0
            for ((i, px) in pixels.withIndex()) {
                if ((px ushr 24) < 128) continue
                val (l, c, h) = argbToLch(px)
                ls[n] = l; cs[n] = c; hs[n] = h
                val x = i % w; val y = i / w
                edge[n] = x < ring || x >= w - ring || y < ring || y >= height - ring
                n++
            }
            return if (n == 0) null else Lch(ls, cs, hs, edge, n)
        }
    }
}

private fun bucket(h: Double) = (h / BUCKET_DEG).toInt().coerceIn(0, BUCKETS - 1)
private fun IntArray.excited(b: Int) = this[(b + BUCKETS - 1) % BUCKETS] + this[b] + this[(b + 1) % BUCKETS]
private fun hueDistance(a: Double, b: Double) = abs(((a - b) % 360 + 540) % 360 - 180)

/** Accumulates chroma-weighted LCh hue vectors, for averaging hues around the circle. */
private class HueMean {
    var a = 0.0; var b = 0.0; var c = 0.0; var count = 0
    fun add(chroma: Double, hue: Double) {
        val rad = Math.toRadians(hue)
        a += chroma * cos(rad); b += chroma * sin(rad); c += chroma; count++
    }
    val hue get() = (Math.toDegrees(atan2(b, a)) + 360) % 360
    /** Mean of the chromas. */
    val chroma get() = c / count
    /** Length of the mean vector: lower than [chroma] when the hues disagree. */
    val netChroma get() = if (count == 0) 0.0 else hypot(a, b) / count
}

/**
 * Neutral art with one vivid colour, or null. The colour must be most of the
 * art's vivid pixels, the art must be mostly muted, and there must be little
 * other colour.
 */
private fun splash(cs: DoubleArray, hs: DoubleArray, n: Int, washTone: Double): ArtColours? {
    val vivid = IntArray(BUCKETS)
    var vividTotal = 0
    for (i in 0 until n) if (cs[i] >= VIVID_CHROMA) { vivid[bucket(hs[i])]++; vividTotal++ }
    if (vividTotal < n * MIN_SPLASH_SHARE) return null
    val top = (0 until BUCKETS).maxBy { vivid.excited(it) }
    if (vivid.excited(top) < vividTotal * SPLASH_PURITY) return null

    val centre = (top + 0.5) * BUCKET_DEG
    val accent = HueMean()
    for (i in 0 until n) if (cs[i] >= VIVID_CHROMA && hueDistance(hs[i], centre) <= BUCKET_DEG * 1.5) accent.add(cs[i], hs[i])
    val splashHue = accent.hue

    val neutral = HueMean()
    var other = 0
    for (i in 0 until n) when {
        cs[i] < MUTED_CHROMA -> neutral.add(cs[i], hs[i])
        hueDistance(hs[i], splashHue) > SPLASH_SPREAD -> other++
    }
    if (neutral.count < n * MIN_MUTED_SHARE || other > n * MAX_OTHER_SHARE) return null
    return ArtColours(
        accentHue = splashHue,
        accentChroma = accent.chroma,
        washHue = neutral.hue,
        washChroma = neutral.netChroma,
        washTone = washTone,
        splash = true,
    )
}

/** Black-and-white art with a fine line of one colour, or null. */
private fun monoSplash(cs: DoubleArray, hs: DoubleArray, n: Int, washTone: Double): ArtColours? {
    val vivid = IntArray(BUCKETS)
    var vividTotal = 0
    var grey = 0
    for (i in 0 until n) {
        if (cs[i] < GREY_CHROMA) grey++
        if (cs[i] >= MONO_SPLASH_CHROMA) { vivid[bucket(hs[i])]++; vividTotal++ }
    }
    if (grey < n * MONO_GREY_SHARE || vividTotal < n * MIN_MONO_SPLASH) return null
    val top = (0 until BUCKETS).maxBy { vivid.excited(it) }
    if (vivid.excited(top) < vividTotal * MONO_PURITY) return null

    val centre = (top + 0.5) * BUCKET_DEG
    val accent = HueMean()
    val neutral = HueMean()
    for (i in 0 until n) {
        if (cs[i] >= MONO_SPLASH_CHROMA && hueDistance(hs[i], centre) <= BUCKET_DEG * 1.5) accent.add(cs[i], hs[i])
        else if (cs[i] < MUTED_CHROMA) neutral.add(cs[i], hs[i])
    }
    return ArtColours(
        accentHue = accent.hue,
        accentChroma = accent.chroma,
        washHue = neutral.hue,
        washChroma = neutral.netChroma,
        washTone = washTone,
        splash = true,
    )
}

/**
 * The general case. Hues are bucketed in 10° steps; each bucket's share
 * counts its ±10° neighbours, so a hue spread over a gradient isn't split.
 */
private fun dominant(ls: DoubleArray, cs: DoubleArray, hs: DoubleArray, edge: BooleanArray, n: Int, washTone: Double): ArtColours? {
    val first = dominant(ls, cs, hs, edge, n, washTone, skipSkin = false) ?: return null
    // Skin took both picks (Step One's faces): the other colours, if there are enough, judged among themselves.
    fun skinHue(h: Double) = h in SKIN_HUES
    if (!skinHue(first.washHue) || !skinHue(first.accentHue) || first.accentChroma >= SKIN_CHROMA) return first
    var others = 0; var anyColour = 0
    for (i in 0 until n) if (cs[i] >= GREY_CHROMA) { anyColour++; if (!isSkin(ls[i], cs[i], hs[i])) others++ }
    if (others < n * MIN_NOT_SKIN || others < anyColour * MIN_NOT_SKIN_PART) return first
    // Only if that finds a colour well away from skin, not just hair or paper.
    return dominant(ls, cs, hs, edge, n, washTone, skipSkin = true)
        ?.takeIf { it.washHue !in SKIN_NEIGHBOURS || it.accentHue !in SKIN_NEIGHBOURS } ?: first
}

private fun isSkin(l: Double, c: Double, h: Double) = h in SKIN_HUES && c < SKIN_CHROMA && l in SKIN_TONES

private fun dominant(
    ls: DoubleArray, cs: DoubleArray, hs: DoubleArray, edge: BooleanArray, n: Int, washTone: Double, skipSkin: Boolean,
): ArtColours? {
    fun skin(i: Int) = isSkin(ls[i], cs[i], hs[i])
    // Without skin, shares are of the colour that's left.
    val total = if (!skipSkin) n else (0 until n).count { cs[it] >= GREY_CHROMA && !skin(it) }
    val pop = IntArray(BUCKETS)
    val edgePop = IntArray(BUCKETS)
    val means = Array(BUCKETS) { HueMean() }
    var colourful = 0
    for (i in 0 until n) {
        if (cs[i] < GREY_CHROMA) continue
        colourful++
        if (skipSkin && skin(i)) continue
        val b = bucket(hs[i])
        pop[b]++
        if (edge[i]) edgePop[b]++
        means[b].add(cs[i], hs[i])
    }
    if (colourful < n * MIN_COLOURFUL || total == 0) return null

    fun share(b: Int) = pop.excited(b).toDouble() / total
    val occupied = (0 until BUCKETS).filter { pop[it] > 0 }
    val biggest = occupied.maxBy { share(it) }
    val accent = occupied.filter { pop[it].toDouble() / total >= MIN_ACCENT_SHARE }
        .maxByOrNull { b ->
            val c = means[b].chroma
            share(b) * 70 + (c - 48) * (if (c < 48) 0.1 else 0.3)
        } ?: biggest
    val splash = accentSplash(cs, hs, n, means[biggest].hue, means[biggest].chroma)
    var wash = biggest
    // The accent is the background's own colour: a second big colour, far enough away, takes it.
    val second = if (hueDistance(means[accent].hue, means[wash].hue) >= SECOND_FAR) null
        else occupied.filter {
            pop[it].toDouble() / total >= MIN_ACCENT_SHARE && (share(it) >= MIN_SECOND_SHARE && means[it].chroma >= SECOND_CHROMA ||
                    share(it) >= VIVID_SECOND_SHARE && means[it].chroma >= VIVID_SECOND_CHROMA) && hueDistance(means[it].hue, means[wash].hue) >= SECOND_FAR
        }.maxByOrNull { share(it) }
    var chosen = second ?: accent
    val other = chosen.takeIf { hueDistance(means[it].hue, means[wash].hue) >= SECOND_FAR } ?: -1
    if (splash == null && other >= 0 && share(other) >= share(wash) * FLIP_SIZE &&
        edgePop.excited(other) >= edgePop.excited(wash) * FLIP_EDGE) {
        chosen = wash; wash = other
    } else if (splash == null && chosen.let { hueDistance(means[it].hue, means[wash].hue) < SECOND_FAR }) {
        // Both picked the same colour, and it sits in the middle: a big far-off colour round it is the background.
        fun edgeRatio(b: Int) = edgePop.excited(b).toDouble() / pop.excited(b).coerceAtLeast(1)
        val rival = occupied.filter { hueDistance(means[it].hue, means[wash].hue) >= SECOND_FAR && share(it) >= share(wash) * RIVAL_SIZE }
            .maxByOrNull { share(it) }
        if (rival != null && edgeRatio(wash) <= SUBJECT_EDGE && edgeRatio(rival) >= GROUND_EDGE) wash = rival
        // Or a far-off colour nearly as big, too muted for an accent: it's the background, the vivid one the accent.
        else if (rival != null && share(rival) >= share(wash) * MUTED_SIZE && means[rival].chroma < SECOND_CHROMA &&
            means[chosen].chroma >= means[rival].chroma * MUTED_RATIO) wash = rival
    }
    val vivid = HueMean()
    for (i in 0 until n) if (cs[i] >= FOREGROUND_CHROMA && hueDistance(hs[i], means[chosen].hue) <= FOREGROUND_SPREAD) vivid.add(cs[i], hs[i])
    val foreground = vivid.takeIf { it.count >= n * MIN_FOREGROUND && it.chroma >= means[chosen].chroma * FOREGROUND_RATIO }
    val picked = foreground ?: means[chosen]
    // Still the background's own colour: a much more vivid splash nearer in hue will do, if it beats the accent too.
    val near = if (splash != null || hueDistance(picked.hue, means[wash].hue) >= NEAR_SPLASH_FAR) null
        else accentSplash(cs, hs, n, means[wash].hue, means[wash].chroma, NEAR_SPLASH_FAR, NEAR_SPLASH_RATIO)
            ?.takeIf { it.chroma >= picked.chroma * NEAR_OVER_ACCENT }
    val shown = splash ?: near ?: picked
    return ArtColours(
        accentHue = shown.hue,
        accentChroma = shown.chroma,
        washHue = means[wash].hue,
        washChroma = means[wash].chroma,
        washTone = washTone,
    )
}

/** [first] with the art's other soft colour as its accent, when both its picks are the same muted one; or null. */
private fun mutedPair(art: Lch, first: ArtColours): ArtColours? {
    if (hueDistance(first.washHue, first.accentHue) >= PAIR_SAME || first.accentChroma >= PAIR_MAX_CHROMA) return null
    val cs = art.cs; val hs = art.hs; val n = art.n
    val pop = IntArray(BUCKETS)
    val means = Array(BUCKETS) { HueMean() }
    for (i in 0 until n) {
        if (cs[i] < GREY_CHROMA || isSkin(art.ls[i], cs[i], hs[i])) continue
        val b = bucket(hs[i])
        pop[b]++
        means[b].add(cs[i], hs[i])
    }
    fun share(b: Int) = pop.excited(b).toDouble() / n
    val big = (0 until BUCKETS).filter { pop[it] >= n * MIN_ACCENT_SHARE }
    val other = big.filter {
        hueDistance(means[it].hue, first.washHue) >= PAIR_FAR && share(it) >= MIN_PAIR_SHARE && means[it].chroma >= PAIR_CHROMA
    }.maxByOrNull { share(it) - means[it].chroma * PAIR_SOFTER } ?: return null

    val vivid = HueMean()
    for (i in 0 until n) if (cs[i] >= PAIR_VIVID && hueDistance(hs[i], means[other].hue) <= PAIR_SPREAD) vivid.add(cs[i], hs[i])
    val accent = vivid.takeIf { it.count >= n * MIN_ACCENT_SHARE } ?: means[other]
    val ground = big.filter {
        hueDistance(means[it].hue, first.washHue) <= PAIR_LEAN && share(it) >= big.maxOf(::share) * PAIR_LEAN_SIZE
    }.maxByOrNull { hueDistance(means[it].hue, accent.hue) }?.let { means[it] }
    return first.copy(
        accentHue = accent.hue,
        accentChroma = accent.chroma,
        washHue = ground?.hue ?: first.washHue,
        washChroma = ground?.chroma ?: first.washChroma,
    )
}

/**
 * A small, single vivid colour well away from [washHue] on art that's
 * otherwise consistently coloured, or null.
 */
private fun accentSplash(
    cs: DoubleArray, hs: DoubleArray, n: Int, washHue: Double, washChroma: Double,
    minFar: Double = ACCENT_SPLASH_FAR, ratio: Double = ACCENT_SPLASH_RATIO,
): HueMean? {
    val far = IntArray(BUCKETS)
    var farTotal = 0
    for (i in 0 until n) {
        if (cs[i] >= ACCENT_SPLASH_CHROMA && hueDistance(hs[i], washHue) > minFar) { far[bucket(hs[i])]++; farTotal++ }
    }
    if (farTotal < n * MIN_ACCENT_SPLASH || farTotal > n * MAX_ACCENT_SPLASH) return null
    val top = (0 until BUCKETS).maxBy { far.excited(it) }
    if (far.excited(top) < farTotal * SPLASH_PURITY) return null

    val centre = (top + 0.5) * BUCKET_DEG
    val accent = HueMean()
    for (i in 0 until n) {
        if (cs[i] >= ACCENT_SPLASH_CHROMA && hueDistance(hs[i], washHue) > minFar &&
            hueDistance(hs[i], centre) <= BUCKET_DEG * 1.5) accent.add(cs[i], hs[i])
    }
    if (accent.chroma < washChroma * ratio) return null
    var other = 0
    for (i in 0 until n) {
        if (cs[i] >= 15.0 && hueDistance(hs[i], washHue) > 40.0 && hueDistance(hs[i], accent.hue) > SPLASH_SPREAD) other++
    }
    return accent.takeIf { other <= n * MAX_ACCENT_OTHER }
}

/**
 * The Now Playing scheme for [art]: accent from the art's accent hue (muted
 * art gives a muted accent, never neon), backgrounds and text tinted with the
 * dominant hue. A splash keeps backgrounds near-grey so the colour is only in
 * the controls. Tones come from [vividDarkScheme], so contrast holds whatever
 * the art.
 */
fun artScheme(art: ArtColours): ArtScheme {
    val chroma = (art.accentChroma * 1.3).coerceIn(32.0, 90.0)
    if (art.splash) {
        val scheme = vividDarkScheme(
            hue = art.accentHue,
            secondaryHue = art.accentHue,
            neutralHue = art.washHue,
            chroma = chroma,
            lowestRed = lowestRedOver(art.washTone),
            // As grey as the art: true grey for black and white, a hint of tint for a cool photo.
            neutralChroma = art.washChroma.coerceAtMost(4.0),
        )
        val wash = Color(lchToArgb(art.washTone, art.washChroma.coerceAtMost(6.0), art.washHue))
        return ArtScheme(scheme, wash)
    }
    val scheme = vividDarkScheme(
        hue = art.accentHue,
        secondaryHue = art.washHue,
        neutralHue = art.washHue,
        chroma = chroma,
        lowestRed = lowestRedOver(art.washTone),
    )
    val wash = Color(lchToArgb(art.washTone, art.washChroma.coerceIn(8.0, 50.0), art.washHue))
    return ArtScheme(scheme, wash)
}

/**
 * For monochrome art, or none: greys only, with a white accent (like the
 * classic streaming apps' play button), so black-and-white covers don't jump to the app's
 * theme colour.
 */
val monochromeArtScheme: ArtScheme = run {
    fun grey(tone: Double) = Color(lchToArgb(tone, 0.0, 0.0))
    val scheme = vividDarkScheme(0.0, chroma = 0.0, neutralChroma = 0.0)
        .copy(primary = grey(95.0), onPrimary = grey(10.0), surfaceTint = grey(95.0))
    ArtScheme(scheme, grey(26.0))
}
