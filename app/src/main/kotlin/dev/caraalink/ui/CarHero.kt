package dev.caraalink.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.caraalink.R
import dev.caraalink.ui.theme.Dash
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** The owner's own car photo, kept as a private copy so the gallery original can be deleted. */
object CarPhoto {
    private const val MAX_SIDE = 1600

    private fun file(context: Context) = File(context.filesDir, "car_photo.jpg")

    fun exists(context: Context) = file(context).exists()

    fun load(context: Context): ImageBitmap? = runCatching {
        val f = file(context)
        if (!f.exists()) null else ImageDecoder.decodeBitmap(ImageDecoder.createSource(f)).asImageBitmap()
    }.getOrNull()

    /** ImageDecoder applies the photo's EXIF rotation; the copy is scaled down so the home screen stays light. */
    fun save(context: Context, uri: Uri): Boolean = runCatching {
        val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
            val w = info.size.width
            val h = info.size.height
            val scale = minOf(1f, MAX_SIDE.toFloat() / maxOf(w, h))
            decoder.setTargetSize((w * scale).toInt().coerceAtLeast(1), (h * scale).toInt().coerceAtLeast(1))
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
        file(context).outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        true
    }.getOrDefault(false)

    fun clear(context: Context) {
        file(context).delete()
    }
}

/**
 * The home screen's centrepiece: the car itself (the owner's photo, or the built-in MPV drawing) on a lit
 * stage whose light follows the connection, with the status as a pill in the corner.
 */
@Composable
fun CarHero(mode: RingMode, label: String, modifier: Modifier = Modifier, onRename: (() -> Unit)? = null) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var version by remember { mutableIntStateOf(0) }
    var photo by remember { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(version) { photo = withContext(Dispatchers.IO) { CarPhoto.load(context) } }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) scope.launch {
            withContext(Dispatchers.IO) { CarPhoto.save(context, uri) }
            version++
        }
    }
    var menu by remember { mutableStateOf(false) }

    val accent = when (mode) {
        RingMode.ALERT -> Dash.Amber
        RingMode.IDLE -> Dash.Muted
        else -> Dash.Teal
    }
    // Static on purpose: no endless animation keeps the screen redrawing (lighter on battery).
    val breath = 1f
    val shape = RoundedCornerShape(28.dp)

    Box(
        modifier
            .fillMaxWidth()
            .aspectRatio(2f)
            .clip(shape)
            .background(Brush.verticalGradient(listOf(Color(0xFFE4EDF0), Color(0xFFF4F7F8))))
            .border(1.dp, if (mode == RingMode.IDLE) Dash.TileBorder else accent.copy(alpha = 0.45f), shape),
    ) {
        val current = photo
        if (current != null) {
            Image(current, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            // Keeps the pill and edit button readable on a bright photo.
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0x66000000), Color.Transparent, Color(0x33000000)))))
        } else {
            // Stage: a soft floor glow under the car in the status colour.
            Canvas(Modifier.fillMaxSize()) {
                val floorY = size.height * 0.9f
                val glow = when (mode) {
                    RingMode.IDLE -> 0.12f
                    RingMode.SPIN -> 0.22f
                    else -> 0.30f * breath
                }
                drawOval(
                    Brush.radialGradient(listOf(accent.copy(alpha = glow), Color.Transparent), center = Offset(size.width / 2, floorY), radius = size.width * 0.48f),
                    topLeft = Offset(size.width * 0.02f, floorY - size.height * 0.09f),
                    size = Size(size.width * 0.96f, size.height * 0.18f),
                )
            }
            Image(
                painterResource(R.drawable.hero_mpv),
                contentDescription = null,
                contentScale = ContentScale.Fit,
                alpha = if (mode == RingMode.IDLE) 0.8f else 1f,
                modifier = Modifier.fillMaxWidth().align(Alignment.BottomCenter).padding(start = 18.dp, end = 18.dp, bottom = 6.dp, top = 40.dp),
            )
        }

        StatusPill(mode, label, accent, breath, Modifier.align(Alignment.TopStart).padding(14.dp))

        Box(Modifier.align(Alignment.TopEnd).padding(10.dp)) {
            Box(
                Modifier.size(38.dp).clip(CircleShape).background(Color(0xE6FFFFFF)).border(1.dp, Dash.TileBorder, CircleShape).clickable { menu = true },
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Rounded.Edit, contentDescription = stringResource(R.string.hero_change_photo), tint = Dash.Text, modifier = Modifier.size(18.dp))
            }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                if (onRename != null) DropdownMenuItem(text = { Text(stringResource(R.string.hero_rename)) }, onClick = {
                    menu = false
                    onRename()
                })
                DropdownMenuItem(text = { Text(stringResource(R.string.hero_change_photo)) }, onClick = {
                    menu = false
                    picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                })
                if (photo != null) DropdownMenuItem(text = { Text(stringResource(R.string.hero_use_drawing)) }, onClick = {
                    menu = false
                    CarPhoto.clear(context)
                    version++
                })
            }
        }
    }
}

@Composable
private fun StatusPill(mode: RingMode, label: String, accent: Color, breath: Float, modifier: Modifier) {
    Row(
        modifier
            .clip(RoundedCornerShape(50))
            .background(Color(0xF2FFFFFF))
            .border(1.dp, accent.copy(alpha = 0.5f), RoundedCornerShape(50))
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val dotAlpha = if (mode == RingMode.SPIN || mode == RingMode.ALERT) breath else 1f
        Box(Modifier.size(8.dp).clip(CircleShape).background(accent.copy(alpha = dotAlpha)))
        Spacer(Modifier.width(8.dp))
        Text(label.uppercase(), color = accent, fontSize = 11.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = 1.6.sp)
    }
}
