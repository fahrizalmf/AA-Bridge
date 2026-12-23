package dev.caraalink.video

import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import dev.caraalink.R
import java.io.File

/**
 * Backgrounds for the car Home: dark gradients with soft glows, the colour of what's playing (Auto),
 * or the owner's own photo (picked on the phone, Settings > Car screen) under a dark veil so text stays
 * readable. Chosen on the phone or with the palette button on the car.
 */
object CarBackgrounds {
    enum class Preset(val key: String, val label: Int) {
        AUTO("auto", R.string.car_bg_auto),
        MIDNIGHT("midnight", R.string.car_bg_midnight),
        AURORA("aurora", R.string.car_bg_aurora),
        SUNSET("sunset", R.string.car_bg_sunset),
        OCEAN("ocean", R.string.car_bg_ocean),
        FOREST("forest", R.string.car_bg_forest),
        GRAPHITE("graphite", R.string.car_bg_graphite),
        PHOTO("photo", R.string.car_bg_photo),
    }

    fun photoFile(context: Context) = File(context.filesDir, "car_background.jpg")

    fun current(context: Context): Preset {
        val key = dev.caraalink.settings.AppSettings.carBackground(context)
        val p = Preset.values().firstOrNull { it.key == key } ?: Preset.AUTO
        return if (p == Preset.PHOTO && !photoFile(context).exists()) Preset.AUTO else p
    }

    /** The palette button on the car: the next one (the photo only when there is one). */
    fun next(context: Context): Preset {
        val all = Preset.values().filter { it != Preset.PHOTO || photoFile(context).exists() }
        val next = all[(all.indexOf(current(context)) + 1) % all.size]
        dev.caraalink.settings.AppSettings.setCarBackground(context, next.key)
        return next
    }

    /** Fills [host] with [preset]; [tint] is the colour of what's playing, used by Auto. */
    fun apply(host: FrameLayout, preset: Preset, tint: Int) {
        val context = host.context
        host.removeAllViews()
        if (preset == Preset.PHOTO) {
            val bmp = runCatching { decode(photoFile(context)) }.getOrNull()
            if (bmp != null) {
                host.addView(ImageView(context).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    setImageBitmap(bmp)
                }, match())
                host.addView(View(context).apply {
                    // A scrim so the cards stay readable: dark at night, a white wash by day.
                    val scrim = if (CarUi.dark) intArrayOf(Color.parseColor("#E00B0D10"), Color.parseColor("#990B0D10"), Color.parseColor("#B30B0D10"))
                        else intArrayOf(Color.parseColor("#E6F2F4F7"), Color.parseColor("#B3F2F4F7"), Color.parseColor("#CCF2F4F7"))
                    background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, scrim)
                }, match())
                return
            }
        }
        host.addView(View(context).apply { background = gradient(context, preset, tint) }, match())
    }

    private fun gradient(context: Context, preset: Preset, tint: Int): Drawable {
        val r = CarUi.dp(context, 560).toFloat()
        fun base(vararg colors: String) = GradientDrawable(GradientDrawable.Orientation.TL_BR, colors.map { Color.parseColor(it) }.toIntArray())
        fun glow(color: Int, alpha: Int, x: Float, y: Float) = GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color)), Color.TRANSPARENT),
        ).apply {
            gradientType = GradientDrawable.RADIAL_GRADIENT
            gradientRadius = r
            setGradientCenter(x, y)
        }
        fun c(hex: String) = Color.parseColor(hex)
        // By day: a soft light grey with the same colours as faint pastel glows, like an electric car's day screen.
        if (!CarUi.dark) {
            val day: Array<Drawable> = when (preset) {
                Preset.MIDNIGHT -> arrayOf(base("#F1F4FA", "#E8EDF6"), glow(c("#3D6BE0"), 40, 0.9f, 0.05f), glow(c("#5E35B1"), 26, 0.1f, 1f))
                Preset.AURORA -> arrayOf(base("#F0F5F4", "#ECEEF3"), glow(c("#1DE9B6"), 44, 0.05f, 0.05f), glow(c("#7C4DFF"), 30, 0.95f, 0.95f))
                Preset.SUNSET -> arrayOf(base("#F8F2F1", "#F1EEF0"), glow(c("#FF7043"), 40, 0.05f, 0.95f), glow(c("#D81B60"), 26, 0.95f, 0.05f))
                Preset.OCEAN -> arrayOf(base("#EEF4F8", "#EAEFF4"), glow(c("#00B8D4"), 40, 0.95f, 0.1f), glow(c("#1E63E9"), 30, 0.05f, 0.95f))
                Preset.FOREST -> arrayOf(base("#F0F5F1", "#ECEFED"), glow(c("#43A047"), 36, 0.05f, 0.1f), glow(c("#00897B"), 28, 0.95f, 0.95f))
                Preset.GRAPHITE -> arrayOf(base("#F2F3F5", "#E6E8EC"))
                Preset.AUTO, Preset.PHOTO -> arrayOf(base("#F2F4F7", "#ECEFF3"), glow(tint, 46, 1f, 0f), glow(tint, 22, 0f, 1f))
            }
            return LayerDrawable(day)
        }
        val layers: Array<Drawable> = when (preset) {
            Preset.MIDNIGHT -> arrayOf(base("#060A18", "#0E1633"), glow(c("#3D6BE0"), 110, 0.9f, 0.05f), glow(c("#5E35B1"), 70, 0.1f, 1f))
            Preset.AURORA -> arrayOf(base("#04100F", "#0B0D10"), glow(c("#1DE9B6"), 90, 0.05f, 0.05f), glow(c("#7C4DFF"), 100, 0.95f, 0.95f))
            Preset.SUNSET -> arrayOf(base("#170A12", "#0B0D10"), glow(c("#FF7043"), 110, 0.05f, 0.95f), glow(c("#D81B60"), 95, 0.95f, 0.05f))
            Preset.OCEAN -> arrayOf(base("#03121C", "#0A0F14"), glow(c("#00B8D4"), 95, 0.95f, 0.1f), glow(c("#1E63E9"), 85, 0.05f, 0.95f))
            Preset.FOREST -> arrayOf(base("#06120B", "#0B0D10"), glow(c("#43A047"), 85, 0.05f, 0.1f), glow(c("#00897B"), 75, 0.95f, 0.95f))
            Preset.GRAPHITE -> arrayOf(base("#15181C", "#0B0D10"), glow(Color.WHITE, 18, 0.9f, 0.0f))
            Preset.AUTO, Preset.PHOTO -> arrayOf(base("#0B0D10", "#0B0D10"), glow(tint, 105, 1f, 0f), glow(tint, 40, 0f, 1f))
        }
        return LayerDrawable(layers)
    }

    /** About full-HD at most; the car screen is smaller. */
    private fun decode(file: File): android.graphics.Bitmap? {
        if (!file.exists()) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= 1280 && bounds.outHeight / (sample * 2) >= 720) sample *= 2
        return BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
    }

    private fun match() = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
}
