package com.limbu.nexaos

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.RectF
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Build
import android.text.TextPaint
import android.text.TextUtils
import androidx.annotation.RequiresApi

fun Int.alpha(a: Float): Int = (this and 0xFFFFFF) or ((Color.alpha(this) * a).toInt().coerceIn(0, 255) shl 24)

object Fonts {
    lateinit var light: Typeface
    lateinit var bold: Typeface
    fun init(c: Context) {
        if (::light.isInitialized) return
        light = try { Typeface.createFromAsset(c.assets, "font/light.ttf") } catch (_: Exception) { Typeface.DEFAULT }
        bold = try { Typeface.createFromAsset(c.assets, "font/semibold.ttf") } catch (_: Exception) { Typeface.DEFAULT_BOLD }
    }
}

/**
 * Draws the theme: glass, text, symbols. All sizes are on a 1080 wide canvas; the view
 * scales it to the real screen. [ox], [oy] say where the canvas sits on the wallpaper, so
 * the glass always bends the part of the wallpaper that is really behind it.
 */
class Painter(val ctx: Context, var look: Look) {
    var k: Canvas = Canvas()
    var ox = 0f
    var oy = 0f
    /** true: another app is behind the panel (blurred by Android), so no wallpaper inside the glass */
    var see = false
    /** the height of the wallpaper on the 1080 wide canvas */
    private val tall: Float get() = 1080f * look.sharp.height / look.sharp.width

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val tp = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG)
    private val bmp = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
    private val r = RectF()
    private val path = Path()
    private val m = Matrix()
    private var lens: Any? = null
    private var softShader: BitmapShader? = null
    private var deepShader: BitmapShader? = null
    private var shaderFor: Look? = null

    private fun shaders() {
        if (shaderFor === look) return
        shaderFor = look
        fun sh(b: Bitmap) = BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).also {
            m.setScale(1080f / b.width, tall / b.height)
            it.setLocalMatrix(m)
            if (Build.VERSION.SDK_INT >= 33) it.filterMode = BitmapShader.FILTER_MODE_LINEAR
        }
        softShader = sh(look.soft)
        deepShader = sh(look.deep)
    }

    /** The wallpaper itself, [a] = how much of the heavy panel blur is mixed in. */
    fun wallpaper(h: Float, a: Float = 0f, shade: Int = 0) {
        r.set(0f, 0f, 1080f, h)
        if (a < 1f) k.drawBitmap(look.sharp, null, r.also { it.bottom = tall }, bmp)
        if (a > 0f) {
            bmp.alpha = (a * 255).toInt().coerceIn(0, 255)
            k.drawBitmap(look.deep, null, r.also { it.bottom = tall }, bmp)
            bmp.alpha = 255
        }
        if (shade != 0) k.drawColor(shade)
    }

    /**
     * One piece of glass. [white] = extra white in the body, [on] = filled with a colour
     * (a switched on button), [a] = how visible it is.
     */
    fun glass(x: Float, y: Float, w: Float, h: Float, radius: Float, white: Float = 0f, on: Int = 0, a: Float = 1f, deep: Boolean = false) {
        if (a <= .01f || w < 2 || h < 2) return
        val rad = minOf(radius, w / 2, h / 2)
        val tint = Cfg.tint / 50f
        val body = ((if (look.dark) .07f else .30f) + white) * tint
        val edge = Cfg.edge / 60f
        shaders()
        if (on != 0) {
            r.set(x, y, x + w, y + h)
            fill.shader = null
            fill.color = on.alpha(a)
            k.drawRoundRect(r, rad, rad, fill)
            rim(x, y, w, h, rad, a * .7f * edge)
            return
        }
        if (see) {
            r.set(x, y, x + w, y + h)
            fill.shader = null
            fill.color = (if (look.dark) 0x5C20242E else 0x99F4F7FC.toInt()).alpha(a)
            k.drawRoundRect(r, rad, rad, fill)
            rim(x, y, w, h, rad, a * edge)
            return
        }
        if (Build.VERSION.SDK_INT >= 33 && k.isHardwareAccelerated && !Cfg.lowGlass) {
            lensGlass(x, y, w, h, rad, body, edge, a, deep)
            return
        }
        r.set(x, y, x + w, y + h)
        fill.shader = if (deep) deepShader else softShader
        m.setScale(1080f / look.soft.width, tall / look.soft.height)
        m.postTranslate(-ox, -oy)
        fill.shader?.setLocalMatrix(m)
        fill.color = Color.WHITE
        fill.alpha = (a * 255).toInt()
        fill.colorFilter = lift(look.dark)
        k.drawRoundRect(r, rad, rad, fill)
        fill.colorFilter = null
        fill.shader = null
        fill.color = 0xFFFFFFFF.toInt().alpha(body.coerceIn(0f, .8f) * a)
        k.drawRoundRect(r, rad, rad, fill)
        // back to canvas space for the lens
        m.setScale(1080f / look.soft.width, tall / look.soft.height)
        softShader?.setLocalMatrix(m)
        deepShader?.setLocalMatrix(m)
        rim(x, y, w, h, rad, a * edge)
    }

    private var liftDark: ColorMatrixColorFilter? = null
    private var liftLight: ColorMatrixColorFilter? = null
    private fun lift(dark: Boolean): ColorMatrixColorFilter {
        (if (dark) liftDark else liftLight)?.let { return it }
        val cm = ColorMatrix().apply { setSaturation(if (dark) 1.12f else 1.25f) }
        cm.postConcat(ColorMatrix(floatArrayOf(1.10f, 0f, 0f, 0f, 14f, 0f, 1.10f, 0f, 0f, 14f, 0f, 0f, 1.10f, 0f, 14f, 0f, 0f, 0f, 1f, 0f)))
        return ColorMatrixColorFilter(cm).also { if (dark) liftDark = it else liftLight = it }
    }

    /** Hairline: bright along the top and bottom, a faint dark line down the sides. */
    private fun rim(x: Float, y: Float, w: Float, h: Float, rad: Float, a: Float) {
        r.set(x + 1, y + 1, x + w - 1, y + h - 1)
        line.strokeWidth = 2.2f
        val hi = Color.WHITE.alpha((.62f * a).coerceIn(0f, 1f))
        val side = (if (look.dark) Color.BLACK else 0xFF35507A.toInt()).alpha((.16f * a).coerceIn(0f, 1f))
        val lo = Color.WHITE.alpha((.42f * a).coerceIn(0f, 1f))
        val t = (rad * .55f / h).coerceIn(.04f, .45f)
        line.shader = LinearGradient(0f, y, 0f, y + h, intArrayOf(hi, side, side, lo), floatArrayOf(0f, t, 1 - t, 1f), Shader.TileMode.CLAMP)
        k.drawRoundRect(r, rad, rad, line)
        line.shader = null
    }

    @RequiresApi(33)
    private fun lensGlass(x: Float, y: Float, w: Float, h: Float, rad: Float, body: Float, edge: Float, a: Float, deep: Boolean) {
        val s = (lens as? RuntimeShader) ?: try {
            RuntimeShader(LENS).also { lens = it }
        } catch (_: Throwable) {
            Cfg.lowGlass = true
            return
        }
        s.setInputShader("bg", (if (deep) deepShader else softShader)!!)
        s.setFloatUniform("size", w, h)
        s.setFloatUniform("rad", rad)
        s.setFloatUniform("off", x + ox, y + oy)
        s.setFloatUniform("body", body.coerceIn(0f, .8f))
        s.setFloatUniform("edge", edge.coerceIn(0f, 1.7f))
        s.setFloatUniform("band", minOf(30f, minOf(w, h) * .22f))
        s.setFloatUniform("sat", if (look.dark) 1.12f else 1.25f)
        s.setFloatUniform("vis", a)
        s.setFloatUniform("lite", if (look.dark) 0f else 1f)
        k.save()
        k.translate(x, y)
        fill.shader = s
        fill.color = Color.WHITE
        k.drawRect(0f, 0f, w, h, fill)
        fill.shader = null
        k.restore()
    }

    fun rect(x: Float, y: Float, w: Float, h: Float, rad: Float, c: Int) {
        r.set(x, y, x + w, y + h)
        fill.shader = null
        fill.color = c
        k.drawRoundRect(r, rad, rad, fill)
    }

    fun circle(x: Float, y: Float, rr: Float, c: Int) {
        fill.shader = null
        fill.color = c
        k.drawCircle(x, y, rr, fill)
    }

    fun arc(x: Float, y: Float, rr: Float, w: Float, from: Float, sweep: Float, c: Int) {
        line.shader = null
        line.color = c
        line.strokeWidth = w
        line.strokeCap = Paint.Cap.ROUND
        r.set(x - rr, y - rr, x + rr, y + rr)
        k.drawArc(r, from, sweep, false, line)
        line.strokeCap = Paint.Cap.BUTT
    }

    fun poly(c: Int, vararg p: Float) {
        path.rewind()
        path.moveTo(p[0], p[1])
        for (i in 2 until p.size step 2) path.lineTo(p[i], p[i + 1])
        path.close()
        fill.shader = null
        fill.color = c
        k.drawPath(path, fill)
    }

    /** [y] is the middle of the capital letters. [an]: 0 left, 1 centre, 2 right. Returns the width drawn. */
    fun text(s: String, x: Float, y: Float, size: Float, an: Int = 0, bold: Boolean = false, c: Int = look.ink, a: Float = 1f, max: Float = 0f): Float {
        tp.typeface = if (bold) Fonts.bold else Fonts.light
        // Inter Light is thin at small sizes, so small text is drawn a little heavier.
        tp.isFakeBoldText = !bold && size < 40
        tp.textSize = size
        tp.color = c.alpha(a)
        tp.shader = null
        val t = if (max > 0 && tp.measureText(s) > max) TextUtils.ellipsize(s, tp, max, TextUtils.TruncateAt.END).toString() else s
        val w = tp.measureText(t)
        k.drawText(t, if (an == 0) x else if (an == 1) x - w / 2 else x - w, y + size * .36f, tp)
        return w
    }

    fun measure(s: String, size: Float, bold: Boolean = false): Float {
        tp.typeface = if (bold) Fonts.bold else Fonts.light
        tp.isFakeBoldText = !bold && size < 40
        tp.textSize = size
        return tp.measureText(s)
    }

    /** Big clock numbers made of glass: see-through body, lit top and bottom edges. */
    fun glassText(s: String, x: Float, y: Float, size: Float) {
        tp.typeface = Fonts.bold
        tp.isFakeBoldText = false
        tp.textSize = size
        val w = tp.measureText(s)
        path.rewind()
        tp.getTextPath(s, 0, s.length, x - w / 2, y + size * .36f, path)
        // Joins the overlapping strokes of a number (like the 4) into one outline.
        path.fillType = Path.FillType.WINDING
        path.op(path, Path(path), Path.Op.UNION)
        val top = y - size * .38f
        val bot = y + size * .38f
        fill.shader = LinearGradient(0f, top, 0f, bot,
            if (look.dark) intArrayOf(0xCCFFFFFF.toInt(), 0x80FFFFFF.toInt(), 0xA6FFFFFF.toInt())
            else intArrayOf(0xB3182236.toInt(), 0x8C22304C.toInt(), 0xA6182236.toInt()),
            floatArrayOf(0f, .55f, 1f), Shader.TileMode.CLAMP)
        fill.color = Color.WHITE
        k.drawPath(path, fill)
        fill.shader = null
        line.strokeWidth = 2.4f
        line.shader = LinearGradient(0f, top, 0f, bot, intArrayOf(0xF2FFFFFF.toInt(), 0x33FFFFFF, 0xB3FFFFFF.toInt()),
            floatArrayOf(0f, .5f, 1f), Shader.TileMode.CLAMP)
        k.drawPath(path, line)
        line.shader = null
    }

    fun symbol(name: String, x: Float, y: Float, s: Float, c: Int = look.ink, a: Float = 1f) {
        val b = Icons.ui(ctx, name) ?: return
        mask(b, x, y, s, c, a)
    }

    fun mask(b: Bitmap, x: Float, y: Float, s: Float, c: Int, a: Float = 1f) {
        bmp.colorFilter = PorterDuffColorFilter(c or (255 shl 24), PorterDuff.Mode.SRC_IN)
        bmp.alpha = (a * Color.alpha(c)).toInt().coerceIn(0, 255)
        r.set(x, y, x + s, y + s)
        k.drawBitmap(b, null, r, bmp)
        bmp.colorFilter = null
        bmp.alpha = 255
    }

    fun image(b: Bitmap, x: Float, y: Float, w: Float, h: Float, a: Float = 1f) {
        bmp.alpha = (a * 255).toInt().coerceIn(0, 255)
        r.set(x, y, x + w, y + h)
        k.drawBitmap(b, null, r, bmp)
        bmp.alpha = 255
    }

    /** An app icon in the theme's style. */
    fun icon(app: IconKey, x: Float, y: Float, s: Float, a: Float = 1f) {
        if (look.icons == ICONS_CLEAR) {
            glass(x, y, s, s, s * .25f, a = a)
            val b = Icons.clear(ctx, app)
            if (b.second) { val q = s * .84f; mask(b.first, x + (s - q) / 2, y + (s - q) / 2, q, look.ink, a * .96f) }
            else { val q = s * .66f; image(b.first, x + (s - q) / 2, y + (s - q) / 2, q, q, a * .95f) }
            return
        }
        // soft shadow
        for (i in 3 downTo 1) rect(x + 4 - i, y + 5 - i + 3, s - 8 + 2f * i, s - 6 + 2f * i, s * .25f, Color.BLACK.alpha(.045f * a))
        image(Icons.tile(ctx, app, look), x, y, s, s, a)
    }

    fun battery(x: Float, y: Float, pct: Int, charging: Boolean, c: Int = look.ink) {
        rect(x, y - 17, 62f, 34f, 11f, c.alpha(.35f))
        k.save()
        k.clipRect(x, y - 17, x + 62 * pct / 100f, y + 17)
        rect(x, y - 17, 62f, 34f, 11f, if (charging) 0xFF34C759.toInt() else if (pct <= 15) 0xFFFF453A.toInt() else c)
        k.restore()
        rect(x + 65, y - 6, 4f, 12f, 2f, c.alpha(.5f))
        val inv = if (charging || pct <= 15) Color.WHITE else if (look.dark) 0xFF14161E.toInt() else Color.WHITE
        text("$pct", x + 31, y, 25f, 1, true, inv)
    }

    companion object {
        /** The lens: blurred wallpaper, bent near the edge, lit along the top and bottom. */
        private const val LENS = """
            uniform shader bg;
            uniform float2 size;
            uniform float2 off;
            uniform float rad;
            uniform float body;
            uniform float edge;
            uniform float band;
            uniform float sat;
            uniform float vis;
            uniform float lite;
            float sd(float2 p, float2 b) {
                float2 q = abs(p) - b + rad;
                return min(max(q.x, q.y), 0.0) + length(max(q, float2(0.0))) - rad;
            }
            half4 main(float2 p) {
                float2 b = size * 0.5;
                float2 q = p - b;
                float d = sd(q, b);
                float cover = clamp(0.5 - d, 0.0, 1.0);
                if (cover <= 0.0) { return half4(0.0); }
                float2 n = float2(sd(q + float2(1.0, 0.0), b) - sd(q - float2(1.0, 0.0), b),
                                  sd(q + float2(0.0, 1.0), b) - sd(q - float2(0.0, 1.0), b));
                n = n / max(length(n), 0.001);
                float t = clamp(1.0 + d / band, 0.0, 1.0);
                float2 at = p + off - n * (t * t * t * band * 2.6 * edge);
                float3 c = float3(bg.eval(at).rgb);
                float g = dot(c, float3(0.333));
                c = clamp(g + (c - g) * sat, 0.0, 1.0) * 1.10 + 0.055;
                c = mix(c, float3(1.0), body);
                float up = abs(n.y);
                c += (1.0 - c) * (t * t * 0.16 * edge * up);
                float hair = clamp(1.6 - abs(-d - 1.3), 0.0, 1.0);
                float top = q.y < 0.0 ? 0.66 : 0.50;
                c += (1.0 - min(c, 1.0)) * hair * pow(up, 1.6) * top * edge;
                c *= 1.0 - hair * pow(abs(n.x), 3.0) * (0.20 + 0.10 * lite) * edge;
                c = clamp(c, 0.0, 1.0);
                float al = cover * vis;
                return half4(half3(c * al), half(al));
            }
        """
    }
}
