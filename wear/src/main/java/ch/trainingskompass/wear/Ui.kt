package ch.trainingskompass.wear

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.ScalingLazyListScope
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.material.ChipColors
import androidx.wear.compose.material.ChipDefaults
import androidx.wear.compose.material.Icon
import androidx.wear.compose.material.MaterialTheme
import androidx.wear.compose.material.Text

/**
 * Gestaltung der Uhr-App: Aufbau wie Samsung Health (grosse Zahlen in Kacheln, Pulszonen-Bogen am Rand,
 * Hauptknopf unten), Farben und Berglandschaft wie die 4Peak-App (Indigo → Violett, Erledigtes im Alpenglühen).
 */
object Brand {
    val Blue = Color(0xFF5444FF)
    val Violet = Color(0xFF8A4DFF)
    val Soft = Color(0xFFB4A9FF)
    val Tile = Color(0xFF1A1630)
    val TileHi = Color(0xFF2A2450)
    val Muted = Color(0xFFB9B3D0)
    /** Alpenglühen: Erledigtes und Bestleistungen */
    val Peach = Color(0xFFFFB48D)
    val grad: Brush get() = Brush.linearGradient(listOf(Blue, Violet))
    /** Hintergrund: oben ein Hauch Indigo, unten schwarz (OLED) */
    val bg: Brush get() = Brush.verticalGradient(0f to Color(0xFF241A6B), 0.42f to Color(0xFF0C0A1C), 1f to Color.Black)
    /** Pulszonen wie bei Samsung Health: blau, grün, gelb, orange, rot */
    val zones = listOf(Color(0xFF3D9BFF), Color(0xFF3DDC84), Color(0xFFFFD23F), Color(0xFFFF9F2E), Color(0xFFFF4D5E))
}

fun zoneColor(z: Int): Color = if (z in 1..5) Brand.zones[z - 1] else Brand.Muted

@Composable
fun gradChip(): ChipColors = ChipDefaults.gradientBackgroundChipColors(startBackgroundColor = Brand.Blue, endBackgroundColor = Brand.Violet)

@Composable
fun Logo(height: Dp) {
    Image(painterResource(R.drawable.ic_logo), contentDescription = "4Peak", modifier = Modifier.height(height))
}

private class Sky(val top: Color, val mid: Color, val low: Color, val star: Boolean)

private fun sky(hour: Int) = when (hour) {
    in 5..8 -> Sky(Color(0xFF312C97), Color(0xFF7651D2), Color(0xFFF09E8F), false)
    in 9..15 -> Sky(Color(0xFF3037CF), Color(0xFF5757EA), Color(0xFFA8A0FF), false)
    in 16..20 -> Sky(Color(0xFF1F1866), Color(0xFF6A38C6), Color(0xFFEF8B70), true)
    else -> Sky(Color(0xFF0B0A2A), Color(0xFF1D175C), Color(0xFF47339F), true)
}

/** Berglandschaft wie auf dem Handy: Himmel nach Tageszeit, der Gipfel in der Mitte ist dein Training, geschafft leuchtet er. */
@Composable
fun MountainScene(done: Boolean, hour: Int = java.time.LocalTime.now().hour) {
    Canvas(Modifier.fillMaxSize()) {
        val w = size.width
        val h = size.height
        val s = sky(hour)
        fun path(vararg p: Pair<Float, Float>) = Path().apply {
            p.forEachIndexed { i, (x, y) -> if (i == 0) moveTo(x * w, y * h) else lineTo(x * w, y * h) }
            close()
        }
        drawRect(Brush.verticalGradient(0f to s.top, 0.45f to s.mid, 0.74f to s.low))
        if (s.star) for ((x, y) in listOf(0.22f to 0.2f, 0.36f to 0.11f, 0.68f to 0.13f, 0.8f to 0.25f, 0.14f to 0.36f, 0.88f to 0.4f)) {
            drawCircle(Color.White.copy(alpha = 0.6f), 1.2.dp.toPx(), Offset(x * w, y * h))
        }
        drawPath(path(0f to 0.62f, 0.13f to 0.54f, 0.27f to 0.62f, 0.44f to 0.53f, 0.7f to 0.61f, 0.86f to 0.51f, 1f to 0.6f, 1f to 1f, 0f to 1f), Color(0xFF3B2F96).copy(alpha = 0.6f))
        val left = path(0.5f to 0.43f, 0.525f to 0.55f, 0.485f to 0.66f, 0.53f to 0.8f, 0.5f to 1f, 0.02f to 1f)
        val right = path(0.5f to 0.43f, 0.525f to 0.55f, 0.485f to 0.66f, 0.53f to 0.8f, 0.5f to 1f, 0.98f to 1f)
        if (done) {
            drawPath(left, Brush.verticalGradient(listOf(Color(0xFFFFC4A3), Color(0xFFE97FA0), Color(0xFF6A3FC4)), startY = 0.43f * h, endY = h))
            drawPath(right, Color(0xFF54309F))
            drawPath(path(0.5f to 0.43f, 0.42f to 0.53f, 0.46f to 0.515f, 0.5f to 0.555f, 0.54f to 0.515f, 0.58f to 0.53f), Color(0xFFFFF3EA))
        } else {
            drawPath(left, Color(0xFF8B7DFF))
            drawPath(right, Color(0xFF4A3CB8))
        }
        drawRect(Brush.verticalGradient(0.6f to Color.Transparent, 0.86f to Color(0xFF0F0C2B), 1f to Color.Black))
    }
}

/** Kachel mit kleiner Beschriftung und grosser Zahl */
@Composable
fun Tile(label: String, value: String, modifier: Modifier = Modifier, valueColor: Color = Color.White, unit: String? = null, big: Boolean = true) {
    Column(
        modifier.clip(RoundedCornerShape(16.dp)).background(Brand.Tile).padding(horizontal = 6.dp, vertical = 5.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(label, fontSize = 11.sp, color = Brand.Muted, maxLines = 1)
        Row(verticalAlignment = Alignment.Bottom) {
            Text(value, fontSize = if (big) 24.sp else 18.sp, fontWeight = FontWeight.Bold, color = valueColor, maxLines = 1)
            if (unit != null) Text(" $unit", fontSize = 11.sp, color = Brand.Muted, modifier = Modifier.padding(bottom = 3.dp))
        }
    }
}

/** Form des Randknopfs: oben abgerundet, unten folgt er dem runden Glas */
private class EdgeShape(private val inset: Dp) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline = with(density) {
        val half = size.width / 2
        val radius = half - inset.toPx()
        val centerY = size.height - half
        val flank = radius * 0.72f
        val corner = CornerRadius(minOf(size.height * 0.45f, 22.dp.toPx()))
        val glass = Path().apply { addOval(Rect(half - radius, centerY - radius, half + radius, centerY + radius)) }
        val top = Path().apply {
            addRoundRect(RoundRect(half - flank, 0f, half + flank, size.height, corner, corner, CornerRadius.Zero, CornerRadius.Zero))
        }
        Outline.Generic(Path().apply { op(glass, top, PathOperation.Intersect) })
    }
}

/** Hauptknopf unten am Rand: immer an derselben Stelle und auch mit nassen Fingern leicht zu treffen */
@Composable
fun EdgeButton(label: String, modifier: Modifier = Modifier, height: Dp = 50.dp, inset: Dp = 4.dp, onClick: () -> Unit) {
    Box(
        modifier.fillMaxWidth().height(height).clip(EdgeShape(inset)).background(Brand.grad).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label, fontSize = 16.sp, fontWeight = FontWeight.Bold, color = Color.White, textAlign = TextAlign.Center, maxLines = 1,
            overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 42.dp, end = 42.dp, bottom = 6.dp + inset / 2),
        )
    }
}

/** Liste mit festem Hauptknopf am unteren Rand */
@Composable
fun EdgeList(label: String?, onClick: () -> Unit, top: Dp = 32.dp, content: ScalingLazyListScope.() -> Unit) {
    Box(Modifier.fillMaxSize()) {
        ScalingLazyColumn(
            modifier = Modifier.fillMaxSize(),
            state = rememberScalingLazyListState(initialCenterItemIndex = 0),
            contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = top, bottom = if (label == null) 40.dp else 62.dp),
            autoCentering = null,
            content = content,
        )
        if (label != null) {
            Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(66.dp).background(Brush.verticalGradient(0f to Color.Transparent, 0.4f to Color.Black)))
            EdgeButton(label, Modifier.align(Alignment.BottomCenter), onClick = onClick)
        }
    }
}

/** Runder Nebenknopf (zurück, weiter) */
@Composable
fun RoundButton(size: Dp, label: String, enabled: Boolean = true, font: Int = 20, onClick: () -> Unit) {
    Box(
        Modifier.size(size).clip(CircleShape).background(Brand.TileHi).alpha(if (enabled) 1f else 0.35f).clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Text(label, fontSize = font.sp, fontWeight = FontWeight.Bold, color = Color.White, maxLines = 1) }
}

/** Pillenknopf; primary = Verlauf */
@Composable
fun Pill(label: String, primary: Boolean = false, onClick: () -> Unit) {
    val m = Modifier.clip(RoundedCornerShape(50)).let { if (primary) it.background(Brand.grad) else it.background(Brand.TileHi) }
    Box(m.clickable(onClick = onClick).padding(horizontal = 15.dp, vertical = 7.dp), contentAlignment = Alignment.Center) {
        Text(label, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = Color.White)
    }
}

/** Sätze als Punkte: erledigt hell, aktueller Satz als Verlaufs-Strich */
@Composable
fun SetDots(done: Int, total: Int, warm: Boolean = false) {
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
        repeat(total.coerceIn(1, 8)) { i ->
            val cur = i == done
            val m = Modifier.size(width = if (cur) 16.dp else 6.dp, height = 6.dp).clip(CircleShape)
            Box(
                when {
                    cur && !warm -> m.background(Brand.grad)
                    cur -> m.background(Brand.Soft)
                    i < done -> m.background(Brand.Peach)
                    else -> m.background(Color.White.copy(alpha = 0.18f))
                },
            )
        }
    }
}

@Composable
fun HeartIcon(color: Color, size: Dp = 14.dp) {
    Icon(painterResource(R.drawable.ic_heart), contentDescription = null, tint = color, modifier = Modifier.size(size))
}

/** Pulszonen-Bogen am linken Rand (unten sitzt der Hauptknopf); die aktuelle Zone leuchtet */
@Composable
fun ZoneArc(zone: Int) {
    Canvas(Modifier.fillMaxSize().padding(4.dp)) {
        val w = 5.dp.toPx()
        val inset = w
        val seg = 11.5f
        val gap = 3.5f
        val start = 137f // links unten, Zone 1 zuerst
        for (i in 0 until 5) {
            val on = zone == i + 1
            val sw = if (on) w * 1.5f else w
            drawArc(
                color = Brand.zones[i].copy(alpha = if (zone == 0 || on) 1f else 0.3f),
                startAngle = start + i * seg + gap / 2,
                sweepAngle = seg - gap,
                useCenter = false,
                topLeft = Offset(inset, inset),
                size = Size(size.width - 2 * inset, size.height - 2 * inset),
                style = Stroke(width = sw, cap = StrokeCap.Round),
            )
        }
    }
}

/** Fortschrittsring am Rand, oben offen für die Uhrzeit */
@Composable
fun EdgeProgress(progress: Float, color: Color = Brand.Soft) {
    Canvas(Modifier.fillMaxSize().padding(4.dp)) {
        val w = 5.dp.toPx()
        val tl = Offset(w, w)
        val sz = Size(size.width - 2 * w, size.height - 2 * w)
        val start = -60f
        val total = 300f
        drawArc(color.copy(alpha = 0.16f), start, total, false, tl, sz, style = Stroke(w, cap = StrokeCap.Round))
        val p = progress.coerceIn(0f, 1f)
        if (p > 0f) drawArc(Brush.sweepGradient(listOf(Brand.Blue, Brand.Peach, Brand.Violet, Brand.Blue)), start, total * p, false, tl, sz, style = Stroke(w, cap = StrokeCap.Round))
    }
}

/** Dünner Rahmen im Verlauf für die gewählte Kachel */
fun Modifier.gradBorder(on: Boolean): Modifier = if (on) this.border(1.5.dp, Brand.grad, RoundedCornerShape(18.dp)) else this
