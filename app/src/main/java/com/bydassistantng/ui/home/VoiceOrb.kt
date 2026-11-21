package com.bydassistantng.ui.home

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.bydassistantng.data.OrbTemplate
import com.bydassistantng.ui.theme.LocalNeonLook
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.sin

/** What the orb shows. */
enum class OrbMode { IDLE, LISTENING, THINKING, SPEAKING, ERROR }

fun HomeUiState.orbMode(): OrbMode = when (this) {
    HomeUiState.Idle -> OrbMode.IDLE
    HomeUiState.Listening -> OrbMode.LISTENING
    HomeUiState.Connecting, HomeUiState.Thinking, is HomeUiState.Dispatching -> OrbMode.THINKING
    is HomeUiState.Speaking -> OrbMode.SPEAKING
    is HomeUiState.Error -> OrbMode.ERROR
}

/**
 * The talk button at the centre of Home: a glowing, living orb that says what the assistant is doing without words
 * and — while listening or speaking — reacts to the real sound in the cabin ([level], 0..1, from [com.bydassistantng.audio.VoiceLevel]).
 *
 * Four [OrbTemplate] looks share the same glow, thinking sweep and press feel; only the centrepiece differs:
 *  - [OrbTemplate.AURORA]: a lit sphere in a slow pool of drifting colour;
 *  - [OrbTemplate.PULSE]: rings that breathe out from a neon core, faster and wider with the voice;
 *  - [OrbTemplate.WAVE]: a circular waveform that rides the voice;
 *  - [OrbTemplate.CONSTELLATION]: an orbiting field of particles linked by faint lines.
 *
 * State moves smoothly: idle breathes, listening/speaking swell with the voice, thinking runs an arc, error goes red and
 * still. With motion off in Settings every look is drawn as one calm, representative frame, told apart by colour and icon.
 */
@Composable
fun VoiceOrb(
    mode: OrbMode,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    template: OrbTemplate = OrbTemplate.AURORA,
    level: Float = 0f,
    size: Dp = 200.dp,
) {
    val look = LocalNeonLook.current
    val moving = look.motion && mode != OrbMode.ERROR

    // Colours ease between states so a change never snaps.
    val accent by animateColorAsState(
        if (mode == OrbMode.ERROR) Color(0xFFFF4D5E) else look.accent, tween(450), label = "accent",
    )
    val accent2 by animateColorAsState(
        if (mode == OrbMode.ERROR) Color(0xFFFF8A5E) else look.accent2, tween(450), label = "accent2",
    )

    // A single driven value for the voice, and a free-running clock for the procedural motion. The value attacks
    // fast and falls away slowly, so the orb snaps to a word and relaxes between them like a real meter.
    val levelState = rememberUpdatedState(level)
    val modeState = rememberUpdatedState(mode)
    val movingState = rememberUpdatedState(moving)
    var amp by remember { mutableStateOf(0.35f) }
    var phase by remember { mutableStateOf(0f) }
    LaunchedEffect(Unit) {
        var last = 0L
        while (true) {
            withFrameNanos { t ->
                val dt = if (last == 0L) 0f else ((t - last) / 1_000_000_000f).coerceIn(0f, 0.05f)
                last = t
                val mv = movingState.value
                if (mv) phase += dt
                val target = when {
                    !mv -> 0.35f
                    modeState.value == OrbMode.IDLE -> 0.14f + 0.07f * (0.5f + 0.5f * sin(phase * 1.3f))
                    modeState.value == OrbMode.THINKING -> 0.2f
                    modeState.value == OrbMode.LISTENING || modeState.value == OrbMode.SPEAKING ->
                        maxOf(levelState.value, 0.06f)
                    else -> 0f
                }
                val tau = if (target > amp) 0.07f else 0.26f
                amp += (target - amp) * (1f - exp(-dt / tau))
            }
        }
    }

    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val press by animateFloatAsState(if (pressed) 0.95f else 1f, spring(stiffness = 900f), label = "press")
    val spin = (phase * 150f) % 360f

    Box(modifier = modifier.size(size), contentAlignment = Alignment.Center) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val c = Offset(this.size.width / 2, this.size.height / 2)
            val r = this.size.minDimension / 2
            val core = r * 0.5f

            drawHalo(c, r, core, accent, accent2, amp, mode)
            when (template) {
                OrbTemplate.AURORA -> drawAurora(c, r, core, accent, accent2, amp, phase)
                OrbTemplate.PULSE -> drawPulse(c, core, accent, accent2, amp, phase, mode)
                OrbTemplate.WAVE -> drawWave(c, core, accent, accent2, amp, phase)
                OrbTemplate.CONSTELLATION -> drawConstellation(c, core, accent, accent2, amp, phase)
            }
            if (mode == OrbMode.THINKING) drawThinkingArc(c, core, accent, accent2, spin, moving)
            if (template != OrbTemplate.WAVE && template != OrbTemplate.AURORA) drawCore(c, core, accent, accent2, amp)
        }
        // The tap target is the orb itself, not the glow around it.
        Box(
            modifier = Modifier
                .size(size * 0.56f)
                .scale(press)
                .clip(CircleShape)
                .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClickLabel = contentDescription, onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = if (mode == OrbMode.IDLE || mode == OrbMode.ERROR) Icons.Filled.Mic else Icons.Filled.Stop,
                contentDescription = contentDescription,
                tint = Color(0xFF02040A),
                modifier = Modifier.size(size * 0.17f),
            )
        }
    }
}

// ── Shared pieces ───────────────────────────────────────────────────────────────────────────

/** The soft bloom behind everything, wider while busy and with the voice. */
private fun DrawScope.drawHalo(c: Offset, r: Float, core: Float, accent: Color, accent2: Color, amp: Float, mode: OrbMode) {
    val glow = when (mode) { OrbMode.IDLE -> 0.8f; OrbMode.ERROR -> 0.6f; else -> 1f }
    val reach = r * (0.9f + 0.1f * amp)
    drawCircle(
        brush = Brush.radialGradient(
            listOf(accent.copy(alpha = 0.30f * glow), accent2.copy(alpha = 0.10f * glow), Color.Transparent),
            center = c, radius = reach,
        ),
        radius = reach, center = c,
    )
    // The quiet guide ring that is always there.
    drawCircle(color = accent.copy(alpha = 0.18f), radius = core * 1.32f, center = c, style = Stroke(width = 1.5.dp.toPx()))
}

/** A lit neon disc, lifted from the top-left, used as the centre of the Pulse and Constellation looks. */
private fun DrawScope.drawCore(c: Offset, core: Float, accent: Color, accent2: Color, amp: Float) {
    val cr = core * (0.9f + 0.1f * amp)
    drawCircle(
        brush = Brush.radialGradient(
            listOf(accent.copy(alpha = 0.95f), accent2.copy(alpha = 0.8f), Color(0xFF0B0F18)),
            center = Offset(c.x - cr * 0.32f, c.y - cr * 0.38f), radius = cr * 1.7f,
        ),
        radius = cr, center = c,
    )
    drawCircle(
        brush = Brush.radialGradient(
            listOf(Color.White.copy(alpha = 0.32f), Color.Transparent),
            center = Offset(c.x - cr * 0.34f, c.y - cr * 0.42f), radius = cr * 0.55f,
        ),
        radius = cr, center = c,
    )
    drawCircle(color = Color.White.copy(alpha = 0.16f), radius = cr, center = c, style = Stroke(width = 1.dp.toPx()))
}

/** The rotating sweep that marks "thinking". */
private fun DrawScope.drawThinkingArc(c: Offset, core: Float, accent: Color, accent2: Color, spin: Float, moving: Boolean) {
    val rr = core * 1.32f
    rotate(if (moving) spin else 0f, pivot = c) {
        drawArc(
            brush = Brush.sweepGradient(listOf(Color.Transparent, accent, accent2), center = c),
            startAngle = -90f, sweepAngle = 90f, useCenter = false,
            topLeft = Offset(c.x - rr, c.y - rr), size = Size(rr * 2, rr * 2),
            style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round),
        )
    }
}

// ── Templates ───────────────────────────────────────────────────────────────────────────────

/** AURORA: a lit sphere sitting in a slow pool of drifting accent light. */
private fun DrawScope.drawAurora(c: Offset, r: Float, core: Float, accent: Color, accent2: Color, amp: Float, phase: Float) {
    val blobs = 3
    for (i in 0 until blobs) {
        val speed = 0.25f + i * 0.12f
        val ang = phase * speed + i * 2.2f
        val dist = core * (0.3f + 0.12f * sin(phase * 0.7f + i))
        val pos = Offset(c.x + cos(ang) * dist, c.y + sin(ang) * dist)
        val col = if (i % 2 == 0) accent else accent2
        val rad = core * (0.85f + 0.2f * sin(phase + i))
        drawCircle(
            brush = Brush.radialGradient(
                listOf(col.copy(alpha = 0.16f * (0.6f + 0.4f * amp)), Color.Transparent),
                center = pos, radius = rad,
            ),
            radius = rad, center = pos,
        )
    }
    // The sphere, lifted from the top-left and swelling gently with the voice.
    val cr = core * (0.92f + 0.12f * amp)
    drawCircle(
        brush = Brush.radialGradient(
            listOf(accent.copy(alpha = 0.95f), accent2.copy(alpha = 0.82f), Color(0xFF0B0F18)),
            center = Offset(c.x - cr * 0.34f, c.y - cr * 0.4f), radius = cr * 1.65f,
        ),
        radius = cr, center = c,
    )
    drawCircle(
        brush = Brush.radialGradient(
            listOf(Color.White.copy(alpha = 0.34f), Color.Transparent),
            center = Offset(c.x - cr * 0.35f, c.y - cr * 0.44f), radius = cr * 0.55f,
        ),
        radius = cr, center = c,
    )
    drawCircle(color = Color.White.copy(alpha = 0.16f), radius = cr, center = c, style = Stroke(width = 1.dp.toPx()))
}

/** PULSE: rings breathing out of the core, faster and wider with the voice. */
private fun DrawScope.drawPulse(c: Offset, core: Float, accent: Color, accent2: Color, amp: Float, phase: Float, mode: OrbMode) {
    val speed = 0.45f + amp * 0.7f
    for (k in 0 until 3) {
        val p = ((phase * speed) + k / 3f) % 1f
        val radius = core * (0.7f + p * 1.25f)
        val col = if (k % 2 == 0) accent else accent2
        drawCircle(
            color = col.copy(alpha = (1f - p) * (0.14f + 0.55f * amp)),
            radius = radius, center = c,
            style = Stroke(width = (1.5f + 2f * amp).dp.toPx()),
        )
    }
}

/** WAVE: a circular waveform that rides the voice. */
private fun DrawScope.drawWave(c: Offset, core: Float, accent: Color, accent2: Color, amp: Float, phase: Float) {
    val steps = 90
    val baseR = core * 1.02f
    val reach = (0.1f + 0.6f * amp) * core
    val path = Path()
    for (i in 0..steps) {
        val a = (i.toFloat() / steps) * (2f * PI.toFloat())
        val w = (sin(a * 3f + phase * 2.2f) * 0.5f +
            sin(a * 5f - phase * 1.7f) * 0.3f +
            sin(a * 8f + phase * 3.1f) * 0.2f)
        val rr = baseR + w * reach
        val p = Offset(c.x + cos(a) * rr, c.y + sin(a) * rr)
        if (i == 0) path.moveTo(p.x, p.y) else path.lineTo(p.x, p.y)
    }
    path.close()
    // A faint inner fill so the shape has body, then the bright edge.
    drawPath(path, brush = Brush.radialGradient(listOf(accent.copy(alpha = 0.18f), Color.Transparent), center = c, radius = core * 1.7f))
    drawPath(path, color = accent, style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round))
    // A small lit disc behind the icon.
    val cr = core * 0.72f
    drawCircle(
        brush = Brush.radialGradient(
            listOf(accent.copy(alpha = 0.9f), accent2.copy(alpha = 0.7f), Color(0xFF0B0F18)),
            center = Offset(c.x - cr * 0.3f, c.y - cr * 0.36f), radius = cr * 1.7f,
        ),
        radius = cr, center = c,
    )
    drawCircle(color = Color.White.copy(alpha = 0.14f), radius = cr, center = c, style = Stroke(width = 1.dp.toPx()))
}

/** CONSTELLATION: an orbiting field of particles linked by faint lines, livelier with the voice. */
private fun DrawScope.drawConstellation(c: Offset, core: Float, accent: Color, accent2: Color, amp: Float, phase: Float) {
    val n = 10
    val pts = ArrayList<Offset>(n)
    for (i in 0 until n) {
        val dir = if (i % 2 == 0) 1f else -1f
        val speed = 0.2f + (i % 5) * 0.06f
        val ang = phase * speed * dir + i * 2.399963f
        val rf = 0.5f + 0.4f * ((i * 0.137f) % 1f) + amp * 0.12f * sin(phase * 1.5f + i)
        val rr = core * (1.28f * rf)
        pts.add(Offset(c.x + cos(ang) * rr, c.y + sin(ang) * rr))
    }
    val linkMax = core * 0.95f
    for (i in 0 until n) {
        for (j in i + 1 until n) {
            val d = hypot(pts[i].x - pts[j].x, pts[i].y - pts[j].y)
            if (d < linkMax) {
                val a = (1f - d / linkMax) * (0.1f + 0.3f * amp)
                drawLine(accent.copy(alpha = a), pts[i], pts[j], strokeWidth = 1.dp.toPx())
            }
        }
    }
    for (i in 0 until n) {
        val col = if (i % 3 == 0) accent2 else accent
        drawCircle(col.copy(alpha = 0.9f), radius = (1.6f + 2f * amp).dp.toPx(), center = pts[i])
    }
}
