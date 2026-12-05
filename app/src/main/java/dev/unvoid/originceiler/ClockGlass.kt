package dev.unvoid.originceiler

import android.content.res.Configuration
import android.graphics.BitmapShader
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import android.view.View
import java.lang.ref.WeakReference
import java.util.Collections
import java.util.WeakHashMap

/**
 * The shared glass (KyantGlass) on clock digits of any shape: [ClockLiquidGlassShader] builds the
 * digits' 3D profile from their alpha, everything else (blur, refraction, dispersion, rim light
 * following the tilt, saturation, brightness, dimming, tint) comes from the glass settings. The
 * lock wallpaper is what the digits refract.
 */
object ClockGlass {
    private val shaders = WeakHashMap<View, RuntimeShader>()
    private val applied = Collections.newSetFromMap(Collections.synchronizedMap(WeakHashMap<View, Boolean>()))
    private val retries = WeakHashMap<View, Int>()
    private var listening = false

    private val fallback by lazy { RuntimeShader("half4 main(float2 c) { return half4(0.92, 0.94, 0.98, 1.0); }") }

    /** Puts (or refreshes) the glass on [view]; [tint] is an optional clock colour dyeing it. */
    fun apply(view: View, tint: Int = 0) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val context = view.context
        KyantGlass.ensureConfig(context)
        listen()
        val w = view.width
        val h = view.height
        if (w <= 0 || h <= 0) {
            view.post { if (view in applied || view.isAttachedToWindow) apply(view, tint) }
            return
        }
        applied += view
        tints[view] = tint
        val cfg = KyantGlass.config
        val dm = view.resources.displayMetrics
        val density = dm.density

        // Everything the effect is built from, except the light angle. A tilt changes only that
        // angle: same key means we can reuse the bound backdrop, matrix and effect instead of
        // rebuilding a BitmapShader, a Matrix and a RenderEffect eight times a second.
        val blurPx = cfg[KyantGlass.KEY_CLOCK_BLUR].coerceIn(0, 60) * density
        val backdropNow = runCatching { ScreenBackdropSource.getLockBackdrop(context) }.getOrNull()
            ?: runCatching { ScreenBackdropSource.getBackdrop(context) }.getOrNull()
        val blurredNow = backdropNow?.takeIf { !it.isRecycled }?.let { blurred(it, blurPx) }
        val where = IntArray(2)
        view.getLocationOnScreen(where)
        val key = appearanceKey(cfg, w, h, tint, blurredNow, where)
        val boundEffect = effects[view]
        // Without a backdrop the retry chain must keep running, so the fast path only applies
        // once the wallpaper is actually bound (or the retries are used up).
        val settled = blurredNow != null || (retries[view] ?: 0) >= 20
        if (boundEffect != null && keys[view] == key && settled) {
            shaders[view]?.setFloatUniform("lightAngle", KyantGlassLight.angle(context, cfg[KyantGlass.KEY_HIGHLIGHT_ANGLE]))
            view.setRenderEffect(boundEffect)
            return
        }
        val hl = cfg[KyantGlass.KEY_CLOCK_HIGHLIGHT].coerceIn(0, 100) / 100f
        // The clock's own tint: strength, then a colour from hue / colourfulness / lightness.
        val tintAlpha = (cfg[KyantGlass.KEY_CLOCK_TINT].coerceIn(0, 100) * 2.55f).toInt()
        val surface = Color.HSVToColor(floatArrayOf(
            cfg[KyantGlass.KEY_CLOCK_TINT_HUE].mod(360).toFloat(),
            cfg[KyantGlass.KEY_CLOCK_TINT_CHROMA].coerceIn(0, 100) / 100f,
            cfg[KyantGlass.KEY_CLOCK_TINT_LIGHTNESS].coerceIn(0, 100) / 100f
        ))
        val lens = if (cfg[KyantGlass.KEY_MATERIAL] == 1) 0f else 1f

        val shader = shaders.getOrPut(view) { RuntimeShader(ClockLiquidGlassShader.AGSL_SOURCE) }
        shader.setFloatUniform("refractHeight", cfg[KyantGlass.KEY_CLOCK_EDGE].coerceAtLeast(0) * density * lens)
        shader.setFloatUniform("refractAmount", cfg[KyantGlass.KEY_CLOCK_REFRACTION].coerceAtLeast(0) * density * lens * 0.5f)
        shader.setFloatUniform("dispersion", if (cfg.on(KyantGlass.KEY_DISPERSION)) 1f else 0f)
        shader.setFloatUniform("lightAngle", KyantGlassLight.angle(context, cfg[KyantGlass.KEY_HIGHLIGHT_ANGLE]))
        shader.setFloatUniform("rimWidth", maxOf(0.75f * density, 1.5f))
        shader.setFloatUniform("rimAlpha", hl)
        shader.setFloatUniform("sheenWidth", 4f * density)
        shader.setFloatUniform("sheenAlpha", hl * 0.22f)
        shader.setFloatUniform("saturation", cfg[KyantGlass.KEY_CLOCK_SATURATION].coerceIn(0, 300) / 100f)
        shader.setFloatUniform("brightness", 1f + cfg[KyantGlass.KEY_CLOCK_BRIGHTNESS].coerceIn(-90, 200) / 100f)
        shader.setFloatUniform("dim", cfg[KyantGlass.KEY_CLOCK_DIM].coerceIn(0, 90) / 100f)
        shader.setFloatUniform("surfaceTint", Color.red(surface) / 255f, Color.green(surface) / 255f, Color.blue(surface) / 255f, tintAlpha / 255f)
        if (tint != 0) {
            shader.setFloatUniform("tintColor", Color.red(tint) / 255f, Color.green(tint) / 255f, Color.blue(tint) / 255f, 1f)
            shader.setFloatUniform("tintStrength", 25f)
        } else {
            shader.setFloatUniform("tintColor", 1f, 1f, 1f, 0f)
            shader.setFloatUniform("tintStrength", 0f)
        }

        val blurred = blurredNow
        if (blurred != null) {
            retries.remove(view)
            val bitmapShader = BitmapShader(blurred, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            bitmapShader.setFilterMode(BitmapShader.FILTER_MODE_LINEAR)
            val matrix = Matrix()
            val loc = where
            matrix.postScale(dm.widthPixels.coerceAtLeast(1) / blurred.width.toFloat(), dm.heightPixels.coerceAtLeast(1) / blurred.height.toFloat())
            matrix.postTranslate(-loc[0].toFloat(), -loc[1].toFloat())
            // A scaled clock (the iOS lockscreen shrinks it under notifications): screen pixels
            // map back into the view's own, unscaled coordinates.
            var sx = 1f
            var sy = 1f
            var v: View? = view
            while (v != null) {
                sx *= v.scaleX
                sy *= v.scaleY
                v = v.parent as? View
            }
            if (sx > 0.01f && sy > 0.01f && (sx != 1f || sy != 1f)) matrix.postScale(1f / sx, 1f / sy)
            bitmapShader.setLocalMatrix(matrix)
            shader.setInputShader("backdrop", bitmapShader)
            shader.setFloatUniform("hasBackdrop", 1f)
        } else {
            shader.setInputShader("backdrop", fallback)
            shader.setFloatUniform("hasBackdrop", 0f)
            // The wallpaper is read asynchronously: look again shortly.
            val n = retries[view] ?: 0
            if (n < 20) {
                retries[view] = n + 1
                view.postDelayed({ if (view in applied) apply(view, tints[view] ?: 0) }, 250L)
            }
        }
        val effect = RenderEffect.createRuntimeShaderEffect(shader, "content")
        view.setRenderEffect(effect)
        effects[view] = effect
        keys[view] = key
    }

    /**
     * Everything [apply] bakes into the effect except the light angle. Two calls with the same key
     * differ only in tilt, so the backdrop shader, its matrix and the effect can be reused as is.
     */
    private fun appearanceKey(
        cfg: KyantGlass.Config,
        w: Int,
        h: Int,
        tint: Int,
        blurred: android.graphics.Bitmap?,
        loc: IntArray
    ): Long {
        var k = 1125899906842597L
        fun mix(v: Long) { k = k * 31 + v }
        mix(w.toLong()); mix(h.toLong()); mix(tint.toLong())
        mix(System.identityHashCode(blurred).toLong())
        mix(loc[0].toLong()); mix(loc[1].toLong())
        for (key in APPEARANCE_KEYS) mix(cfg[key].toLong())
        return k
    }

    private val tints = WeakHashMap<View, Int>()

    /** The effect last bound to a view, reused while only the light moves. */
    private val effects = WeakHashMap<View, RenderEffect>()

    /** The [appearanceKey] that effect was built from. */
    private val keys = WeakHashMap<View, Long>()

    /** Settings that change what the effect draws; a tilt does not touch any of them. */
    private val APPEARANCE_KEYS = listOf(
        KyantGlass.KEY_CLOCK_EDGE,
        KyantGlass.KEY_CLOCK_REFRACTION,
        KyantGlass.KEY_DISPERSION,
        KyantGlass.KEY_HIGHLIGHT_ANGLE,
        KyantGlass.KEY_CLOCK_HIGHLIGHT,
        KyantGlass.KEY_CLOCK_TINT,
        KyantGlass.KEY_CLOCK_TINT_HUE,
        KyantGlass.KEY_CLOCK_TINT_CHROMA,
        KyantGlass.KEY_CLOCK_TINT_LIGHTNESS,
        KyantGlass.KEY_MATERIAL,
        KyantGlass.KEY_CLOCK_SATURATION,
        KyantGlass.KEY_CLOCK_BRIGHTNESS,
        KyantGlass.KEY_CLOCK_DIM,
        KyantGlass.KEY_CLOCK_BLUR
    )

    /** The wallpaper blurred by the glass Blur setting (a quarter size is plenty under blur). */
    private var blurSource: java.lang.ref.WeakReference<android.graphics.Bitmap>? = null
    private var blurRadius = -1f
    private var blurResult: android.graphics.Bitmap? = null

    private fun blurred(source: android.graphics.Bitmap, radiusPx: Float): android.graphics.Bitmap? {
        blurResult?.let { if (blurSource?.get() === source && blurRadius == radiusPx && !it.isRecycled) return it }
        return runCatching {
            val soft = if (source.config == android.graphics.Bitmap.Config.HARDWARE) source.copy(android.graphics.Bitmap.Config.ARGB_8888, false) else source
            val small = android.graphics.Bitmap.createScaledBitmap(soft, (soft.width / 4).coerceAtLeast(1), (soft.height / 4).coerceAtLeast(1), true)
            val out = if (radiusPx / 4f >= 0.5f) KyantGlass.blurSoftware(small, radiusPx / 4f) else small
            blurSource = java.lang.ref.WeakReference(source)
            blurRadius = radiusPx
            blurResult = out
            out
        }.getOrNull()
    }

    fun clear(view: View) {
        effects.remove(view)
        keys.remove(view)
        shaders.remove(view)
        if (!applied.remove(view)) return
        view.setRenderEffect(null)
    }

    fun isApplied(view: View) = view in applied

    /** Settings and the light baked into the effect: re-apply on changes / tilt. */
    private fun listen() {
        if (listening) return
        listening = true
        val refresh = {
            synchronized(applied) { applied.toList() }.forEach { v ->
                if (v.isAttachedToWindow && v.isShown) v.post { if (v in applied) apply(v, tints[v] ?: 0) }
            }
        }
        KyantGlass.onConfigChanged(refresh)
        KyantGlassLight.addListener(refresh)
    }
}

