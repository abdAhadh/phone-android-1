package app.phoneagent

import android.app.Activity
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.Canvas
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sqrt

/*
 * The welcome screen (redesign spec, section 6): pilot pops in and glides to its spot, a band of cubes builds out
 * under the words, and a glass lens visits the app each request needs. Everything runs off one clock, t seconds
 * since the screen appeared, so each part matches the spec's timeline. The intro plays once (13 s); then the grid
 * drifts down 4 rows every 16 s and the lens stops on four icon cubes per cycle until the person signs in.
 * Reduced motion: the end state, still (last line, buttons, grid, lens on the cab cube).
 *
 * Positions are the spec's, on its 390 x 844 board: x is centred on the screen, y scales with the screen's height.
 */

private const val BOARD_W = 390f
private const val LOOP_AT = 14.4f
private const val BUTTONS_AT = 12.9f
private val ACCENT = Color(0xFF5E6AD2)

/** cubic-bezier(x1,y1,x2,y2) as an easing: y for a given x, by Newton steps then bisection. */
private class Bezier(val x1: Float, val y1: Float, val x2: Float, val y2: Float) {
    private fun bx(t: Float) = 3 * (1 - t) * (1 - t) * t * x1 + 3 * (1 - t) * t * t * x2 + t * t * t
    private fun by(t: Float) = 3 * (1 - t) * (1 - t) * t * y1 + 3 * (1 - t) * t * t * y2 + t * t * t
    fun at(x: Float): Float {
        if (x <= 0f) return 0f
        if (x >= 1f) return 1f
        var lo = 0f; var hi = 1f; var t = x
        repeat(20) { val v = bx(t); if (abs(v - x) < 1e-4f) return by(t); if (v < x) lo = t else hi = t; t = (lo + hi) / 2 }
        return by(t)
    }
}
private val POP = Bezier(.34f, 1.45f, .64f, 1f)      // the spec's spring curve (overshoots)
private val GLIDE_FACE = Bezier(.2f, .8f, .2f, 1f)
private val GLIDE_LENS = Bezier(.45f, 0f, .25f, 1f)
private val OUT = Bezier(.22f, 1f, .36f, 1f)

private fun prog(t: Float, from: Float, dur: Float) = ((t - from) / dur).coerceIn(0f, 1f)
private fun lerp(a: Float, b: Float, f: Float) = a + (b - a) * f

/** A cube's place in the repeating 9 x 4 pattern, and the icon it holds (spec: nine icon cubes). */
private data class Cell(val col: Int, val prow: Int)
private val ICONS = mapOf(
    Cell(6, 1) to R.drawable.g_car, Cell(2, 2) to R.drawable.g_chat, Cell(5, 3) to R.drawable.g_music,
    Cell(1, 0) to R.drawable.g_pin, Cell(8, 2) to R.drawable.g_calendar, Cell(3, 0) to R.drawable.g_mail,
    Cell(0, 1) to R.drawable.g_camera, Cell(7, 3) to R.drawable.g_heart, Cell(4, 2) to R.drawable.g_cart,
)

/** One cube on the scrolled grid: column, and row counted from the band's top before any drift. */
private data class Cube(val col: Int, val row: Int) {
    val cell get() = Cell(col, ((row % 4) + 4) % 4)
}
private val CAB = Cube(6, 1)
private val CHAT = Cube(2, 2)
private val MUSIC = Cube(5, 3)

/**
 * Where the lens is and which cube it presses, at time t. Intro: grows in on the cab cube, glides to chat and music,
 * then back to the cab cube, where the loop starts (spec). Loop: four stops each 16 s, each a 1.3 s glide to an icon
 * cube in the upper half of the band, then a 2.7 s ride down with it. Only icon cubes, so it never rests on a plain one.
 */
private class LensPlan {
    data class Stop(val cube: Cube, val start: Float)   // the lens leaves for this cube at `start`
    private val intro = listOf(Stop(CAB, 3.75f), Stop(CHAT, 5.89f), Stop(MUSIC, 8.27f), Stop(CAB, 10.46f))
    private val introArrive = floatArrayOf(4.2f, 6.49f, 8.87f, 11.46f)
    private val loopStops = ArrayList<Stop>()

    fun drift(t: Float): Float = if (t < LOOP_AT) 0f else ((t - LOOP_AT) % 16f) / 16f * 168f
    /** Rows moved down since the loop began (whole cycles), so a cube keeps its identity across the wrap. */
    private fun cycles(t: Float) = if (t < LOOP_AT) 0 else floor((t - LOOP_AT) / 16f).toInt()
    /** The cube's centre y in band coordinates (dp), drift included. */
    fun cubeY(c: Cube, t: Float) = 21f + c.row * 42f + drift(t) + cycles(t) * 168f

    private fun loopStop(k: Int): Stop {
        while (loopStops.size <= k) {
            val i = loopStops.size
            val start = LOOP_AT + i * 4f
            val prev = if (i == 0) CAB else loopStops[i - 1].cube
            // The icon cube whose centre will sit nearest 70 dp below the band's top once the glide ends, in a
            // column away from the last stop, so the lens travels and every stop is in full view while it rides.
            val tArrive = start + 1.3f
            var best: Cube? = null; var bestScore = Float.MAX_VALUE
            val mid = floor((70f - cubeY(Cube(0, 0), tArrive)) / 42f).toInt()   // the row near 70 dp at arrival
            for (row in mid - 3..mid + 3) for (col in 0..8) {
                val c = Cube(col, row)
                if (ICONS[c.cell] == null || c == prev) continue
                val y = cubeY(c, tArrive)
                if (y < 30f || y > 110f) continue
                val score = abs(y - 70f) + (if (abs(col - prev.col) < 2) 60f else 0f) - abs(col - prev.col) * 4f
                if (score < bestScore) { bestScore = score; best = c }
            }
            loopStops.add(Stop(best ?: prev, start))
        }
        return loopStops[k]
    }

    /** (lens centre x col-space, y band dp, lens size 0..1, the cube pressed, when the press began). */
    data class At(val x: Float, val y: Float, val grow: Float, val cube: Cube?, val since: Float, val leaving: Float)

    fun at(t: Float, colX: (Int) -> Float): At {
        if (t < 3.75f) return At(colX(CAB.col), cubeY(CAB, t), 0f, null, 0f, -1f)
        if (t < LOOP_AT) {
            var i = intro.size - 1
            while (i > 0 && t < intro[i].start) i--
            val s = intro[i]
            val grow = POP.at(prog(t, 3.75f, .45f))
            if (i == 0) return At(colX(CAB.col), cubeY(CAB, t), grow, if (t >= 4.2f) CAB else null, 4.2f, -1f)
            val from = intro[i - 1].cube
            val f = GLIDE_LENS.at(prog(t, s.start, introArrive[i] - s.start))
            val x = lerp(colX(from.col), colX(s.cube.col), f)
            val y = lerp(cubeY(from, t), cubeY(s.cube, t), f)
            return if (f >= 1f) At(x, y, 1f, s.cube, introArrive[i], -1f) else At(x, y, 1f, null, 0f, s.start)
        }
        val k = floor((t - LOOP_AT) / 4f).toInt()
        val s = loopStop(k)
        val from = if (k == 0) CAB else loopStop(k - 1).cube
        val f = GLIDE_LENS.at(prog(t, s.start, 1.3f))
        val x = lerp(colX(from.col), colX(s.cube.col), f)
        val y = lerp(cubeY(from, t), cubeY(s.cube, t), f)
        return if (f >= 1f) At(x, y, 1f, s.cube, s.start + 1.3f, -1f) else At(x, y, 1f, null, 0f, s.start)
    }

    /** The cube that was pressed before the lens left at `leaving`, so it can ease back to rest. */
    fun before(t: Float): Cube? {
        if (t < LOOP_AT) {
            var i = intro.size - 1
            while (i > 0 && t < intro[i].start) i--
            return if (i == 0) null else intro[i - 1].cube
        }
        val k = floor((t - LOOP_AT) / 4f).toInt()
        return if (k == 0) CAB else loopStop(k - 1).cube
    }
}

/** The soft press under the lens (spec): 1 to 1.07 in .35 s, .96 by .62 s, 1.05 by .9 s and held. Icon .88, 1.1, 1. */
private fun pressScale(dt: Float): Float = when {
    dt < 0f -> 1f
    dt < .35f -> lerp(1f, 1.07f, OUT.at(dt / .35f))
    dt < .62f -> lerp(1.07f, .96f, OUT.at((dt - .35f) / .27f))
    dt < .9f -> lerp(.96f, 1.05f, OUT.at((dt - .62f) / .28f))
    else -> 1.05f
}
private fun iconScale(dt: Float): Float = when {
    dt < 0f -> 1f
    dt < .3f -> lerp(1f, .88f, OUT.at(dt / .3f))
    dt < .6f -> lerp(.88f, 1.1f, OUT.at((dt - .3f) / .3f))
    dt < .9f -> lerp(1.1f, 1f, OUT.at((dt - .6f) / .3f))
    else -> 1f
}

@Composable
fun Welcome(next: () -> Unit) {
    val ctx = LocalContext.current
    // The phone's animation speed setting: 0 shows the still, anything else runs the intro at that pace.
    val pace = remember {
        android.provider.Settings.Global.getFloat(ctx.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
    }
    val still = pace == 0f
    var t by remember { mutableFloatStateOf(if (still) 14.3f else 0f) }
    LaunchedEffect(still) {
        if (still) return@LaunchedEffect
        val t0 = withFrameNanos { it }
        AgentLog.add("TEST welcome: intro started")
        var logged = false
        while (true) {
            withFrameNanos { now -> t = (now - t0) / 1e9f / pace }
            if (!logged && t > BUTTONS_AT) { logged = true; AgentLog.add("TEST welcome: buttons in") }
        }
    }
    val plan = remember { LensPlan() }
    val icons: Map<Cell, Painter> = ICONS.mapValues { rememberVectorPainter(ImageVector.vectorResource(it.value)) }
    val act = ctx as? Activity

    BoxWithConstraints(Modifier.fillMaxSize().background(Brand.Ground)) {
        val w = maxWidth.value
        val h = maxHeight.value
        val ox = (w - BOARD_W) / 2f          // the board centred on the screen

        // The bottom block sits on the navigation bar, whatever the screen's height: terms, email, google, tagline.
        val navB = androidx.compose.foundation.layout.WindowInsets.navigationBars
            .asPaddingValues().calculateBottomPadding().value
        val termsTop = h - navB - 16f - 18f
        val emailTop = termsTop - 14f - 52f
        val googleTop = emailTop - 12f - 52f
        val tagTop = googleTop - 16f - 20f

        // Top to bottom: pilot and the words as one block, the band, the tagline and buttons. The space left over is
        // shared out so the band has the same room above and below it, and the top block sits a little high.
        val statusT = androidx.compose.foundation.layout.WindowInsets.statusBars
            .asPaddingValues().calculateTopPadding().value
        val wordsH = 112f                         // "hey, i'm pilot." plus a two-line request
        val blockH = 64f + 32f + wordsH           // the face, its gap, the words
        val bandH = (tagTop - statusT - blockH - 3 * 24f).coerceIn(100f, 184f)
        val bandK = bandH / 184f                  // a short screen draws the whole band smaller
        val spare = (tagTop - statusT - blockH - bandH).coerceAtLeast(3 * 16f)
        val faceTop = statusT + spare * .38f
        val wordsTop = faceTop + 64f + 32f
        val bandTop = wordsTop + wordsH + spare * .31f
        val faceCY = faceTop + 32f
        Canvas(Modifier.fillMaxWidth().height(184.dp).offset(y = bandTop.dp).clipToBounds()
            .graphicsLayer { scaleX = bandK; scaleY = bandK; transformOrigin = androidx.compose.ui.graphics.TransformOrigin(.5f, 0f) }) {
            drawBand(t, plan, icons, ox, pilotAt = Offset(28f + 32f, faceCY - bandTop))
        }

        // Pilot: pops in at the centre at 120 dp, then glides to its spot and shrinks to 64 dp.
        val popIn = POP.at(prog(t, .25f, .55f))
        val g = GLIDE_FACE.at(prog(t, 1.3f, .7f))
        val size = lerp(120f, 64f, g)
        val cx = lerp(w / 2f, 28f + 32f, g)
        val cy = lerp(h / 2f, faceCY, g)       // the glide lands straight on the face's place in the layout
        val sc = if (t < .25f) .7f else if (t < .6f) lerp(.7f, 1.06f, popIn) else lerp(1.06f, 1f, prog(t, .6f, .2f))
        // The picture is 2x the ball, the ball centred sideways with its middle at 0.56 of the height; its soft
        // floor shadow is baked in. Once pilot has settled, the idle piece plays from the same resting pose.
        val frame = size * 2f
        val faceMod = Modifier.offset((cx - size).dp, (cy - size * 1.12f).dp).size(frame.dp)
        val idle = welcomeIdle(ctx, still)
        if (idle != null && t >= 2.05f) {
            androidx.compose.ui.viewinterop.AndroidView({ c ->
                android.widget.ImageView(c).apply {
                    setImageDrawable(idle); idle.start(); AgentLog.add("TEST welcome: face plays")
                }
            }, faceMod)
        } else {
            Image(painterResource(R.drawable.pilot_face_big), null,
                faceMod.graphicsLayer { scaleX = sc; scaleY = sc; alpha = prog(t, .25f, .25f); transformOrigin = androidx.compose.ui.graphics.TransformOrigin(.5f, .56f) })
        }

        // The words: line 1 stays; line 2 shows one request at a time, then the last line stays.
        val name = MaterialTheme.typography.displaySmall.copy(fontSize = 28.sp, lineHeight = 36.sp, fontWeight = FontWeight(650))
        // For screen readers the words read as one sentence; the buttons below stay reachable.
        Box(Modifier.offset(x = 28.dp, y = wordsTop.dp).width((w - 56f).dp)
            .clearAndSetSemantics { contentDescription = "hey, i\u2019m pilot. just ask. i can do it in any app on your phone." }) {
            Text("hey, i\u2019m pilot.", style = name, color = Brand.Ink,
                modifier = Modifier.graphicsLayer { alpha = prog(t, 2.2f, .5f) })
            val lines = listOf(Triple("book a cab home.", 3.95f, 5.65f), Triple("text mom i\u2019m on my way.", 5.89f, 7.88f),
                Triple("play something calm.", 8.27f, 10.13f), Triple("just ask. i can do it in any app on your phone.", 10.46f, Float.MAX_VALUE))
            for ((words, from, to) in lines) {
                if (t < from || t > to + .3f) continue
                val inF = OUT.at(prog(t, from, .4f))
                val outF = if (to == Float.MAX_VALUE) 0f else OUT.at(prog(t, to, .3f))
                Text(words, style = name, color = Brand.Ink2, modifier = Modifier.padding(top = 36.dp)
                    .graphicsLayer { alpha = inF * (1 - outF); translationY = ((1 - inF) * 8f - outF * 6f) * density })
            }
        }

        // Tagline, the two sign-in buttons and the terms (from 12.9 s; no scrim behind them).
        val tag = OUT.at(prog(t, BUTTONS_AT + .55f, .6f))
        Text("use your phone by just talking.", style = MaterialTheme.typography.labelLarge, color = Brand.Ink2, textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().offset(y = tagTop.dp).graphicsLayer { alpha = tag; translationY = (1 - tag) * 6f * density })
        GrowButton(t, BUTTONS_AT, googleTop, w, white = true, text = "continue with google", mark = R.drawable.g_google) {
            Account.signIn(act, Account.Method.Google, next)
        }
        GrowButton(t, BUTTONS_AT + .09f, emailTop, w, white = false, text = "continue with email", mark = R.drawable.g_mail) {
            Account.signIn(act, Account.Method.Email, next)
        }
        val terms = OUT.at(prog(t, BUTTONS_AT + .75f, .6f))
        // Smaller than the rest (his ask, Jan 1: "should be in small letters"); already lowercase like all text here.
        Text("by continuing you agree to the terms and privacy policy", style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp, lineHeight = 15.sp),
            color = Brand.Ink3, textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().offset(y = termsTop.dp)
                .graphicsLayer { alpha = terms; translationY = (1 - terms) * 6f * density })
    }
}

/** A sign-in button that starts as a 52 dp pill at its centre, rises 14 dp and grows to full width (spec). */
@Composable
private fun GrowButton(t: Float, at: Float, top: Float, screenW: Float, white: Boolean, text: String, mark: Int, onClick: () -> Unit) {
    val p = prog(t, at, .95f)
    val grow = POP.at(p)
    val full = screenW - 56f
    val bw = lerp(52f, full, grow).coerceAtLeast(52f)
    val words = OUT.at(prog(t, at + .42f, .45f))
    val shape = RoundedCornerShape(10.dp)
    val shown = t >= at
    Box(Modifier.fillMaxWidth().offset(y = top.dp).height(52.dp), contentAlignment = Alignment.Center) {
        Row(Modifier.width(bw.dp).height(52.dp)
            .graphicsLayer { alpha = if (shown) prog(t, at, .15f) else 0f; translationY = (1 - OUT.at(p)) * 14f * density }
            .clip(shape).background(if (white) Brand.Raised else Brand.Fill)
            .then(if (white) Modifier.border(1.dp, Color(0xFFDCDBE0), shape) else Modifier)
            .clickable(enabled = shown, onClick = onClick),
            horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
            if (bw > full * .6f) {
                Row(Modifier.graphicsLayer { alpha = words; translationY = (1 - words) * 5f * density },
                    verticalAlignment = Alignment.CenterVertically) {
                    if (white) Image(painterResource(mark), null, Modifier.size(18.dp))
                    else Glyph(mark, 18.dp, Brand.Ink)
                    Spacer(Modifier.width(10.dp))
                    Text(text, style = MaterialTheme.typography.labelLarge, color = Brand.Ink, maxLines = 1)
                }
            }
        }
    }
}

/** The band: cubes at 55% with grey icons, and inside the lens the same cubes sharp with accent icons. */
private fun DrawScope.drawBand(t: Float, plan: LensPlan, icons: Map<Cell, Painter>, ox: Float, pilotAt: Offset) {
    val d = density
    val colX = { c: Int -> ox + 27f + c * 42f }   // the 9 columns centred: the same margin on both sides
    val lens = plan.at(t, colX)
    val prev = if (lens.leaving >= 0f) plan.before(t) else null
    val bandH = size.height / d

    fun cubeScale(c: Cube): Float {
        val dist = hypot(colX(c.col) - pilotAt.x, plan.cubeY(c, 0f) - pilotAt.y)
        val build = if (t >= LOOP_AT) 1f else POP.at(prog(t, 1.15f + dist / 900f, .8f))
        var s = .4f + .6f * build
        if (lens.cube == c) s *= pressScale(t - lens.since)
        else if (prev == c) s *= lerp(1.05f, 1f, OUT.at(prog(t, lens.leaving, .4f)))
        return s
    }
    fun iconS(c: Cube) = if (lens.cube == c) iconScale(t - lens.since) else 1f
    fun built(c: Cube): Float {
        if (t >= LOOP_AT) return 1f
        val dist = hypot(colX(c.col) - pilotAt.x, plan.cubeY(c, 0f) - pilotAt.y)
        return prog(t, 1.15f + dist / 900f, .25f)
    }

    // Rows that can be in view now, drift included.
    val drift = plan.drift(t)
    val cyc = plan.cubeY(Cube(0, 0), t) - 21f    // drift + whole cycles
    val firstRow = floor((-40f - cyc - 21f) / 42f).toInt()
    val lastRow = floor((bandH + 40f - cyc - 21f) / 42f).toInt() + 1

    fun drawCubes(sharp: Boolean) {
        for (row in firstRow..lastRow) for (col in 0..8) {
            val c = Cube(col, row)
            val cy = plan.cubeY(c, t)
            if (cy < -30f || cy > bandH + 30f) continue
            // Inside the lens only the few cubes it covers are drawn again.
            if (sharp && hypot(colX(col) - lens.x, cy - lens.y) > 30f + 24f) continue
            val a = built(c) * (if (sharp) 1f else .55f)
            if (a <= 0f) continue
            val s = cubeScale(c)
            val center = Offset(colX(col) * d, cy * d)
            val pressed = lens.cube == c || prev == c
            drawCube(center, s, a, lifted = pressed && sharp)
            val ic = icons[c.cell] ?: continue
            val isz = 15f * d * iconS(c) * s
            translate(center.x - isz / 2, center.y - isz / 2) {
                with(ic) { draw(Size(isz, isz), alpha = a, colorFilter = ColorFilter.tint(if (sharp) ACCENT else Color(0xFFBCBBBF))) }
            }
        }
    }

    // Outside the lens: the band at 55%.
    drawCubes(sharp = false)

    // The lens: inside it the cubes are sharp, icons accent; glass rim and tint on top.
    if (lens.grow > 0f) {
        val r = 30f * d * lens.grow
        val lc = Offset(lens.x * d, lens.y * d)
        // shadow 0 12 26 rgba(40,42,90,.18)
        drawCircle(Brush.radialGradient(listOf(Color(0x2E282A5A), Color(0x00282A5A)), center = lc + Offset(0f, 12f * d), radius = r + 26f * d),
            radius = r + 26f * d, center = lc + Offset(0f, 12f * d))
        val circle = Path().apply { addOval(androidx.compose.ui.geometry.Rect(lc, r)) }
        clipPath(circle) {
            drawCircle(Color.White, r, lc)
            drawCubes(sharp = true)
            drawCircle(Brush.radialGradient(listOf(Color(0x005E6AD2), Color(0x295E6AD2)), center = lc, radius = r), r, lc)
        }
        drawCircle(Color(0xF2FFFFFF), r - .5f * d, lc, style = Stroke(1f * d))
        drawCircle(Color(0x385E6AD2), r + .5f * d, lc, style = Stroke(1f * d))
    }

    // 22 dp fades at the band's top and bottom (the band itself never changes size).
    val fade = 34f * d
    val g = Brand.Ground
    drawRect(Brush.verticalGradient(0f to g, .35f to g.copy(alpha = .8f), 1f to g.copy(alpha = 0f), startY = 0f, endY = fade),
        Offset.Zero, Size(size.width, fade))
    drawRect(Brush.verticalGradient(0f to g.copy(alpha = 0f), .65f to g.copy(alpha = .8f), 1f to g, startY = size.height - fade, endY = size.height),
        Offset(0f, size.height - fade), Size(size.width, fade))
}

/** A cube: 30 dp, radius 8, white to #f3f2f5, a 1 dp #e6e5e9 ring and a faint shadow; lifted under the lens. */
private fun DrawScope.drawCube(center: Offset, s: Float, a: Float, lifted: Boolean) {
    val d = density
    val half = 15f * d * s
    val tl = Offset(center.x - half, center.y - half)
    val sz = Size(half * 2, half * 2)
    val rad = CornerRadius(8f * d * s)
    if (lifted) drawRoundRect(Color(0x1F282A5A).copy(alpha = .12f * a), tl + Offset(0f, 6f * d), sz, rad)
    else drawRoundRect(Color(0x0D141318).copy(alpha = .05f * a), tl + Offset(0f, 1f * d), sz, rad)
    drawRoundRect(Brush.verticalGradient(listOf(Color.White, Color(0xFFF3F2F5)), tl.y, tl.y + sz.height), tl, sz, rad, alpha = a)
    drawRoundRect(if (lifted) Color(0xFFE1E0E6) else Color(0xFFE6E5E9), tl, sz, rad, style = Stroke(1f * d), alpha = a)
}

/** pilot's idle piece for the welcome, decoded off the main thread; none when the phone's animations are off. */
@Composable
private fun welcomeIdle(ctx: android.content.Context, still: Boolean): android.graphics.drawable.AnimatedImageDrawable? {
    val d = androidx.compose.runtime.produceState<android.graphics.drawable.AnimatedImageDrawable?>(null, still) {
        if (still) return@produceState
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            try {
                android.graphics.ImageDecoder.decodeDrawable(android.graphics.ImageDecoder.createSource(ctx.resources, R.raw.pilot_welcome_idle))
                    as? android.graphics.drawable.AnimatedImageDrawable
            } catch (e: Exception) { null }
        }
    }
    androidx.compose.runtime.DisposableEffect(d.value) { onDispose { d.value?.stop() } }
    return d.value
}
