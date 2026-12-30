package dev.caraalink.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.caraalink.R
import dev.caraalink.ui.theme.Dash

enum class RingMode { IDLE, SPIN, FULL, ALERT }

/** The dashboard's soft light behind the ring; its colour follows the status. */
fun Modifier.dashGlow(glow: Color): Modifier = background(Dash.Background).drawBehind {
    drawRect(Brush.radialGradient(listOf(glow, Dash.Background), center = Offset(size.width / 2, size.height * 0.3f), radius = size.width * 1.1f))
    // A faint second light low on the screen, under the buttons.
    drawRect(
        Brush.radialGradient(listOf(Dash.Cyan.copy(alpha = 0.07f), Color.Transparent), center = Offset(size.width * 0.15f, size.height * 0.95f), radius = size.width * 0.9f),
    )
}

/** The status ring: spins while searching, fills and breathes when connected, turns amber when it needs the driver. */
@Composable
fun StatusRing(mode: RingMode, icon: Painter, label: String, modifier: Modifier = Modifier) {
    val motion = rememberInfiniteTransition(label = "ring")
    val angle by motion.animateFloat(0f, 360f, infiniteRepeatable(tween(1400, easing = LinearEasing)), label = "spin")
    val breath by motion.animateFloat(0.55f, 1f, infiniteRepeatable(tween(1800), RepeatMode.Reverse), label = "breath")
    val colors = if (mode == RingMode.ALERT) listOf(Dash.Amber, Dash.Orange, Dash.Amber) else listOf(Dash.Teal, Dash.Cyan, Dash.Teal)
    val labelColor = when (mode) {
        RingMode.IDLE -> Dash.Muted
        RingMode.ALERT -> Dash.Amber
        else -> Dash.Teal
    }
    Box(modifier.size(176.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val width = 11.dp.toPx()
            val inset = 14.dp.toPx()
            val arcSize = androidx.compose.ui.geometry.Size(size.width - inset * 2, size.height - inset * 2)
            val topLeft = Offset(inset, inset)
            drawArc(Dash.Track, 0f, 360f, false, topLeft, arcSize, style = Stroke(width))
            if (mode == RingMode.IDLE) return@Canvas
            val brush = Brush.sweepGradient(colors)
            val sweep = if (mode == RingMode.SPIN) 95f else 360f
            val glowAlpha = if (mode == RingMode.SPIN) 0.35f else 0.3f * breath
            rotate(if (mode == RingMode.SPIN) angle else -90f) {
                // Wide faint strokes under the ring read as glow without a blur pass.
                drawArc(brush, 0f, sweep, false, topLeft, arcSize, alpha = glowAlpha * 0.5f, style = Stroke(width * 3.2f, cap = StrokeCap.Round))
                drawArc(brush, 0f, sweep, false, topLeft, arcSize, alpha = glowAlpha, style = Stroke(width * 1.9f, cap = StrokeCap.Round))
                drawArc(brush, 0f, sweep, false, topLeft, arcSize, style = Stroke(width, cap = StrokeCap.Round))
            }
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(icon, contentDescription = null, tint = if (mode == RingMode.IDLE) Dash.Muted else Dash.Text, modifier = Modifier.size(46.dp))
            Spacer(Modifier.height(6.dp))
            Text(label.uppercase(), color = labelColor, fontSize = 11.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = 2.sp)
        }
    }
}

enum class Lamp { ON, OFF, ALERT }

/** One indicator light, like a car's instrument cluster: teal when fine, amber when it needs the driver, dim when off. */
@Composable
fun Telltale(icon: Painter, label: String, lamp: Lamp) {
    val color = when (lamp) {
        Lamp.ON -> Dash.Teal
        Lamp.ALERT -> Dash.Amber
        Lamp.OFF -> Dash.Off
    }
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier.size(48.dp).drawBehind {
                if (lamp != Lamp.OFF) drawCircle(Brush.radialGradient(listOf(color.copy(alpha = 0.3f), Color.Transparent)))
            },
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(24.dp))
        }
        Text(label.uppercase(), color = if (lamp == Lamp.OFF) Dash.Off else Dash.Muted, fontSize = 10.sp, letterSpacing = 1.sp, fontWeight = FontWeight.Bold)
    }
}

/** The main action when things are fine: a teal outline that glows. */
@Composable
fun GlowButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(18.dp)
    Box(
        modifier
            .fillMaxWidth()
            .height(56.dp)
            .shadow(6.dp, shape, ambientColor = Dash.Teal, spotColor = Dash.Teal)
            .clip(shape)
            .background(Brush.horizontalGradient(listOf(Dash.Teal, Dash.Cyan)))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = Dash.OnAccent, fontSize = 15.sp, fontWeight = FontWeight.ExtraBold, textAlign = TextAlign.Center)
    }
}

/** One cell of [StatusCard]. */
class StatusItem(val icon: Painter, val label: String, val value: String, val lamp: Lamp)

/**
 * Server, link and car at a glance: one card, three cells, each an icon in a tinted disc with its name
 * and its state in words ("On", "Cable", "Waiting") coloured like a warning light.
 */
@Composable
fun StatusCard(items: List<StatusItem>, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(22.dp)
    Row(
        modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .clip(shape)
            .background(Dash.Tile)
            .border(1.dp, Dash.TileBorder, shape)
            .padding(vertical = 14.dp),
    ) {
        items.forEachIndexed { i, item ->
            if (i > 0) Box(Modifier.width(1.dp).fillMaxHeight().background(Dash.TileBorder))
            val color = when (item.lamp) {
                Lamp.ON -> Dash.Teal
                Lamp.ALERT -> Dash.Amber
                Lamp.OFF -> Dash.Off
            }
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Box(
                    Modifier.size(40.dp).clip(CircleShape).background(color.copy(alpha = if (item.lamp == Lamp.OFF) 0.08f else 0.16f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(item.icon, contentDescription = null, tint = color, modifier = Modifier.size(22.dp))
                }
                Spacer(Modifier.height(8.dp))
                Text(item.label.uppercase(), color = Dash.Muted, fontSize = 10.sp, letterSpacing = 1.2.sp, fontWeight = FontWeight.Bold)
                Text(item.value, color = if (item.lamp == Lamp.OFF) Dash.Muted else color, fontSize = 13.sp, fontWeight = FontWeight.ExtraBold)
            }
        }
    }
}

/** The main action when something needs the driver. */
@Composable
fun AmberButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Box(
        modifier
            .fillMaxWidth()
            .height(56.dp)
            .shadow(6.dp, RoundedCornerShape(18.dp), ambientColor = Dash.Amber, spotColor = Dash.Amber)
            .clip(RoundedCornerShape(18.dp))
            .background(Brush.horizontalGradient(listOf(Dash.Amber, Dash.Orange)))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = Dash.OnAccent, fontSize = 15.sp, fontWeight = FontWeight.ExtraBold, textAlign = TextAlign.Center)
    }
}

/** The quiet secondary action under the main one. */
@Composable
fun DashLink(text: String, onClick: () -> Unit) {
    Text(
        text,
        color = Dash.Teal,
        fontSize = 14.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.clip(RoundedCornerShape(10.dp)).clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 10.dp),
    )
}

/** The author's name, under the wordmark and at the foot of Settings. */
@Composable
fun Byline(modifier: Modifier = Modifier) {
    // The build in every screenshot a user sends.
    Text(
        "${stringResource(R.string.made_by)} · v${dev.caraalink.BuildConfig.VERSION_NAME} (${dev.caraalink.BuildConfig.GIT_SHA})",
        modifier, color = Dash.Muted, fontSize = 11.sp,
        maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
    )
}

/** "AA BRIDGE" wordmark with the settings gear. */
@Composable
fun DashTopBar(onOpenSettings: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp, top = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        // weight(1f): a long version line must never push the settings gear off the screen.
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
            // The MFLink logo on a white tile (it is drawn for a light background).
            Box(
                Modifier.size(42.dp).clip(RoundedCornerShape(12.dp)).background(androidx.compose.ui.graphics.Color.White)
                    .border(1.dp, Dash.TileBorder, RoundedCornerShape(12.dp)),
                contentAlignment = Alignment.Center,
            ) {
                androidx.compose.foundation.Image(
                    painter = androidx.compose.ui.res.painterResource(R.drawable.mf_logo),
                    contentDescription = null,
                    modifier = Modifier.size(36.dp),
                )
            }
            Spacer(Modifier.width(12.dp))
            Column {
                Text(stringResource(R.string.app_name), color = Dash.Text, fontSize = 18.sp, fontWeight = FontWeight.ExtraBold)
                Byline()
            }
        }
        Spacer(Modifier.width(8.dp))
        Box(Modifier.size(44.dp).clip(CircleShape).background(Dash.Tile).border(1.dp, Dash.TileBorder, CircleShape)) {
            IconButton(onClick = onOpenSettings) {
                Icon(Icons.Rounded.Settings, contentDescription = stringResource(R.string.settings), tint = Dash.Teal)
            }
        }
    }
}
