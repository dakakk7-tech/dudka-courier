package ru.dudka.courier

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.os.Build
import android.util.LruCache
import java.net.URL
import java.util.concurrent.Executors
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView

/** Маленький навигатор поверх других приложений: показывается, когда приложение свернуто и курьер едет по маршруту */
object OverlayNav {
    private var view: LinearLayout? = null
    private var titleV: TextView? = null
    private var textV: TextView? = null
    private var lp: WindowManager.LayoutParams? = null
    @Volatile var wanted = false
    @Volatile private var meLat = Double.NaN
    @Volatile private var meLon = Double.NaN
    @Volatile private var destLat = Double.NaN
    @Volatile private var destLon = Double.NaN
    private var mapV: MiniMapView? = null
    @Volatile private var mapHidden = false
    @Volatile private var routePts: DoubleArray? = null

    /** Маршрут по дорогам: «lat,lon;lat,lon;…» */
    fun setRoute(s: String) {
        val arr = try {
            if (s.isEmpty()) null else {
                val parts = s.split(";")
                val out = DoubleArray(parts.size * 2)
                var k = 0
                for (q in parts) { val c = q.split(","); out[k++] = c[0].toDouble(); out[k++] = c[1].toDouble() }
                out
            }
        } catch (e: Exception) { null }
        routePts = arr
        mapV?.let { it.setRoute(arr) }
    }

    /** Ваше положение (приходит от службы геопозиции) */
    fun setMe(lat: Double, lon: Double) {
        meLat = lat; meLon = lon
        mapV?.let { it.setPoints(meLat, meLon, destLat, destLon) }
    }

    /** Точка ближайшего клиента (has = false — убрать) */
    fun setDest(lat: Double, lon: Double, has: Boolean) {
        if (has) { destLat = lat; destLon = lon } else { destLat = Double.NaN; destLon = Double.NaN; routePts = null; mapV?.setRoute(null) }
        mapV?.let { it.setPoints(meLat, meLon, destLat, destLon) }
    }
    @Volatile private var lastTitle = "Навигация"
    @Volatile private var lastText = ""

    fun canDraw(ctx: Context): Boolean = Build.VERSION.SDK_INT < 23 || Settings.canDrawOverlays(ctx)

    fun remember(title: String, text: String) {
        lastTitle = title
        lastText = text
        val t = titleV
        val x = textV
        if (t != null && x != null) {
            t.post { t.text = title; x.text = text }
        }
    }

    fun show(ctx: Context) {
        if (view != null || !canDraw(ctx)) return
        val app = ctx.applicationContext
        val wm = app.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val dp = app.resources.displayMetrics.density
        val box = LinearLayout(app)
        box.orientation = LinearLayout.VERTICAL
        val bg = GradientDrawable()
        bg.setColor(Color.parseColor("#F211111B"))
        bg.cornerRadius = 16 * dp
        bg.setStroke((1 * dp).toInt(), Color.parseColor("#D946EF"))
        box.background = bg
        box.setPadding((14 * dp).toInt(), (10 * dp).toInt(), (14 * dp).toInt(), (10 * dp).toInt())
        val t = TextView(app)
        t.setTextColor(Color.WHITE)
        t.textSize = 15f
        t.setTypeface(t.typeface, android.graphics.Typeface.BOLD)
        t.text = lastTitle
        val x = TextView(app)
        x.setTextColor(Color.parseColor("#C4C4D4"))
        x.textSize = 12f
        x.text = lastText
        x.maxLines = 3
        val row = LinearLayout(app)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        t.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        val arrow = TextView(app)
        arrow.textSize = 20f
        arrow.setTextColor(Color.parseColor("#D946EF"))
        arrow.gravity = Gravity.CENTER
        arrow.text = if (mapHidden) "\u25BE" else "\u25B4"
        arrow.layoutParams = LinearLayout.LayoutParams((40 * dp).toInt(), (36 * dp).toInt())
        row.addView(t)
        row.addView(arrow)
        box.addView(row)
        box.addView(x)
        val mv = MiniMapView(app)
        mv.layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, (130 * dp).toInt()).also { it.topMargin = (8 * dp).toInt() }
        mv.setPoints(meLat, meLon, destLat, destLon)
        mv.setRoute(routePts)
        mv.visibility = if (mapHidden) View.GONE else View.VISIBLE
        box.addView(mv)
        mapV = mv
        val type = if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY else WindowManager.LayoutParams.TYPE_PHONE
        val p = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT, type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT,
        )
        p.gravity = Gravity.TOP or Gravity.START
        p.x = (12 * dp).toInt()
        p.y = (120 * dp).toInt()
        p.width = (250 * dp).toInt()
        // перетаскивание пальцем; короткое касание открывает приложение
        var sx = 0f; var sy = 0f; var ox = 0; var oy = 0; var moved = false
        box.setOnTouchListener { _: View, e: MotionEvent ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> { sx = e.rawX; sy = e.rawY; ox = p.x; oy = p.y; moved = false; true }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - sx; val dy = e.rawY - sy
                    if (Math.abs(dx) > 8 * dp || Math.abs(dy) > 8 * dp) moved = true
                    if (moved) { p.x = ox + dx.toInt(); p.y = oy + dy.toInt(); try { wm.updateViewLayout(box, p) } catch (e: Exception) {} }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) {
                        app.startActivity(Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
                    }
                    true
                }
                else -> false
            }
        }
        arrow.setOnClickListener {
            mapHidden = !mapHidden
            mv.visibility = if (mapHidden) View.GONE else View.VISIBLE
            arrow.text = if (mapHidden) "\u25BE" else "\u25B4"
            try { wm.updateViewLayout(box, p) } catch (e: Exception) {}
        }
        try {
            wm.addView(box, p)
            view = box; titleV = t; textV = x; lp = p
        } catch (e: Exception) {
            view = null
        }
    }

    fun hide(ctx: Context) {
        val v = view ?: return
        try { (ctx.applicationContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager).removeView(v) } catch (e: Exception) {}
        view = null; titleV = null; textV = null; lp = null; mapV = null
    }
}

/** Мини-карта: плитки OpenStreetMap/OSM, точка «Вы», точка клиента и линия между ними */
class MiniMapView(ctx: Context) : View(ctx) {
    private var aLat = Double.NaN
    private var aLon = Double.NaN
    private var bLat = Double.NaN
    private var bLon = Double.NaN
    private val dens = ctx.resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    init {
        clipToOutline = true
        outlineProvider = object : android.view.ViewOutlineProvider() {
            override fun getOutline(v: View, o: android.graphics.Outline) { o.setRoundRect(0, 0, v.width, v.height, 10 * dens) }
        }
    }

    private var route: DoubleArray? = null
    fun setRoute(r: DoubleArray?) { route = r; postInvalidate() }

    fun setPoints(la: Double, lo: Double, lb: Double, lob: Double) {
        aLat = la; aLon = lo; bLat = lb; bLon = lob
        postInvalidate()
    }

    private fun wx(lon: Double, z: Int): Double = (lon + 180.0) / 360.0 * 256.0 * Math.pow(2.0, z.toDouble())
    private fun wy(lat: Double, z: Int): Double {
        val r = Math.toRadians(lat)
        return (1.0 - Math.log(Math.tan(r) + 1.0 / Math.cos(r)) / Math.PI) / 2.0 * 256.0 * Math.pow(2.0, z.toDouble())
    }

    override fun onDraw(c: Canvas) {
        c.drawColor(Color.parseColor("#1A1A28"))
        val w = width.toFloat(); val h = height.toFloat()
        if (aLat.isNaN() || aLon.isNaN()) {
            paint.color = Color.parseColor("#9494AA"); paint.textSize = 12 * dens; paint.textAlign = Paint.Align.CENTER
            c.drawText("Ищу ваше положение…", w / 2, h / 2, paint)
            return
        }
        val hasB = !bLat.isNaN() && !bLon.isNaN()
        val sc = Math.max(1.0, dens * 0.75)
        var z = 11
        for (zz in 17 downTo 11) {
            if (!hasB) { z = 16; break }
            val dx = Math.abs(wx(aLon, zz) - wx(bLon, zz)) * sc
            val dy = Math.abs(wy(aLat, zz) - wy(bLat, zz)) * sc
            if (dx < w - 60 * dens && dy < h - 50 * dens) { z = zz; break }
        }
        val cx = if (hasB) (wx(aLon, z) + wx(bLon, z)) / 2 else wx(aLon, z)
        val cy = if (hasB) (wy(aLat, z) + wy(bLat, z)) / 2 else wy(aLat, z)
        fun sx(wxv: Double): Float = (w / 2 + (wxv - cx) * sc).toFloat()
        fun sy(wyv: Double): Float = (h / 2 + (wyv - cy) * sc).toFloat()
        val tile = 256.0
        val x0 = Math.floor((cx - w / 2 / sc) / tile).toInt(); val x1 = Math.floor((cx + w / 2 / sc) / tile).toInt()
        val y0 = Math.floor((cy - h / 2 / sc) / tile).toInt(); val y1 = Math.floor((cy + h / 2 / sc) / tile).toInt()
        val n = 1 shl z
        for (tx in x0..x1) for (ty in y0..y1) {
            if (ty < 0 || ty >= n) continue
            val bmp = tileBitmap(z, ((tx % n) + n) % n, ty, this)
            val left = sx(tx * tile); val top = sy(ty * tile)
            if (bmp != null) c.drawBitmap(bmp, null, android.graphics.RectF(left, top, left + (tile * sc).toFloat(), top + (tile * sc).toFloat()), null)
        }
        val ax = sx(wx(aLon, z)); val ay = sy(wy(aLat, z))
        if (hasB) {
            val bx = sx(wx(bLon, z)); val by = sy(wy(bLat, z))
            paint.style = Paint.Style.STROKE; paint.strokeWidth = 3 * dens; paint.color = Color.parseColor("#D946EF")
            paint.pathEffect = DashPathEffect(floatArrayOf(10 * dens, 7 * dens), 0f)
            val rt = route
            if (rt != null && rt.size >= 4) {
                paint.pathEffect = null
                paint.strokeJoin = Paint.Join.ROUND; paint.strokeCap = Paint.Cap.ROUND
                val path = android.graphics.Path()
                var i = 0
                while (i + 1 < rt.size) {
                    val px = sx(wx(rt[i + 1], z)); val py = sy(wy(rt[i], z))
                    if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
                    i += 2
                }
                paint.color = Color.parseColor("#2A0E3A"); paint.strokeWidth = 6.5f * dens; c.drawPath(path, paint)
                paint.color = Color.parseColor("#E879F9"); paint.strokeWidth = 4 * dens; c.drawPath(path, paint)
            } else {
                c.drawLine(ax, ay, bx, by, paint)
            }
            paint.pathEffect = null
            paint.style = Paint.Style.FILL; paint.color = Color.WHITE; c.drawCircle(bx, by, 9 * dens, paint)
            paint.color = Color.parseColor("#D946EF"); c.drawCircle(bx, by, 6.5f * dens, paint)
        }
        paint.style = Paint.Style.FILL; paint.color = Color.parseColor("#554DA3FF"); c.drawCircle(ax, ay, 15 * dens, paint)
        paint.color = Color.WHITE; c.drawCircle(ax, ay, 8 * dens, paint)
        paint.color = Color.parseColor("#4DA3FF"); c.drawCircle(ax, ay, 6 * dens, paint)
    }

    companion object {
        private val cache = LruCache<String, Bitmap>(80)
        private val loading = HashSet<String>()
        private val pool = Executors.newFixedThreadPool(3)

        fun tileBitmap(z: Int, x: Int, y: Int, owner: View): Bitmap? {
            val key = "$z/$x/$y"
            cache.get(key)?.let { return it }
            synchronized(loading) { if (!loading.add(key)) return null }
            pool.execute {
                try {
                    val con = URL("https://tile.openstreetmap.org/$z/$x/$y.png").openConnection() as java.net.HttpURLConnection
                    con.connectTimeout = 6000; con.readTimeout = 8000
                    con.setRequestProperty("User-Agent", "DudkaCourier/1.0 (Android; vape shop courier app)")
                    val bmp = con.inputStream.use { BitmapFactory.decodeStream(it) }
                    if (bmp != null) { cache.put(key, bmp); owner.postInvalidate() }
                } catch (e: Exception) {
                } finally {
                    synchronized(loading) { loading.remove(key) }
                }
            }
            return null
        }
    }
}
