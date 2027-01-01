package com.limbu.nexaos

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import kotlin.math.abs

/** A view drawn on a 1080 wide canvas, with touches given in the same units. */
@SuppressLint("ViewConstructor")
abstract class Canvas1080(c: Context) : View(c) {
    class Zone(val l: Float, val t: Float, val r: Float, val b: Float, val tap: () -> Unit)

    lateinit var p: Painter
    val zones = ArrayList<Zone>()
    val u: Float get() = width / 1080f
    val tall: Float get() = if (width == 0) 2400f else height / u
    protected var downX = 0f
    protected var downY = 0f
    private var vt: VelocityTracker? = null

    fun freshLook() {
        if (width < 2 || height < 2) return
        val l = Look.get(context, width, height)
        if (!::p.isInitialized) p = Painter(context, l) else p.look = l
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) = freshLook()

    override fun onDraw(canvas: Canvas) {
        if (!::p.isInitialized) return
        zones.clear()
        canvas.save()
        canvas.scale(u, u)
        p.k = canvas
        p.ox = 0f
        p.oy = 0f
        paint()
        canvas.restore()
    }

    abstract fun paint()

    fun zone(x: Float, y: Float, w: Float, h: Float, tap: () -> Unit) { zones.add(Zone(x, y, x + w, y + h, tap)) }

    /** The zone drawn last is on top. */
    fun hit(x: Float, y: Float): Zone? = zones.lastOrNull { x >= it.l && x <= it.r && y >= it.t && y <= it.b }

    fun track(e: MotionEvent) {
        if (e.actionMasked == MotionEvent.ACTION_DOWN) { vt?.recycle(); vt = VelocityTracker.obtain() }
        // Raw positions, so a moving window does not disturb the speed.
        vt?.addMovement(e)
    }
    /** Speed in canvas units per second. */
    fun speed(): Pair<Float, Float> {
        val v = vt ?: return 0f to 0f
        v.computeCurrentVelocity(1000)
        return v.xVelocity / u to v.yVelocity / u
    }
    fun far(x: Float, y: Float) = abs(x - downX) > 26 || abs(y - downY) > 26
}

fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t
