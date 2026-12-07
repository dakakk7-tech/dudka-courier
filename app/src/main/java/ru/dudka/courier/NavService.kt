package ru.dudka.courier

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import android.Manifest

/**
 * Фоновая навигация: пока курьер едет по маршруту, приложение остаётся «живым» (постоянное уведомление с поворотом,
 * расстоянием и рейтингом), а положение приходит от самого Android и передаётся странице, даже если экран выключен.
 */
class NavService : Service() {
    private var lm: LocationManager? = null
    private val listener = object : LocationListener {
        override fun onLocationChanged(l: Location) {
            onLoc?.invoke(l.latitude, l.longitude, l.accuracy)
        }
        @Deprecated("нужен для старых версий Android")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
        override fun onProviderEnabled(provider: String) {}
        override fun onProviderDisabled(provider: String) {}
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val title = intent?.getStringExtra("title") ?: "Навигация"
        val text = intent?.getStringExtra("text") ?: ""
        val n = build(this, title, text)
        if (Build.VERSION.SDK_INT >= 29) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION) else startForeground(ID, n)
        running = true
        startLocation()
        return START_NOT_STICKY
    }

    @SuppressLint("MissingPermission")
    private fun startLocation() {
        if (lm != null) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) return
        val m = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        lm = m
        try {
            if (m.isProviderEnabled(LocationManager.GPS_PROVIDER)) m.requestLocationUpdates(LocationManager.GPS_PROVIDER, 2000L, 3f, listener, Looper.getMainLooper())
            if (m.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) m.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 6000L, 20f, listener, Looper.getMainLooper())
        } catch (e: Exception) {
            // нет доступа к определению положения — страница продолжит работать на своей геолокации
        }
    }

    override fun onDestroy() {
        try { lm?.removeUpdates(listener) } catch (e: Exception) {}
        lm = null
        running = false
        super.onDestroy()
    }

    companion object {
        private const val CH = "navigation"
        private const val ID = 7701
        @Volatile var running = false
        /** Положение от Android → странице курьера (выставляет MainActivity) */
        @Volatile var onLoc: ((Double, Double, Float) -> Unit)? = null

        private fun build(ctx: Context, title: String, text: String): Notification {
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(CH) == null) {
                nm.createNotificationChannel(NotificationChannel(CH, "Навигация", NotificationManager.IMPORTANCE_LOW))
            }
            val open = PendingIntent.getActivity(
                ctx, 0,
                Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            return NotificationCompat.Builder(ctx, CH)
                .setSmallIcon(android.R.drawable.ic_dialog_map)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setCategory(NotificationCompat.CATEGORY_NAVIGATION)
                .setContentIntent(open)
                .build()
        }

        fun start(ctx: Context, title: String, text: String) {
            ContextCompat.startForegroundService(ctx, Intent(ctx, NavService::class.java).putExtra("title", title).putExtra("text", text))
        }

        fun update(ctx: Context, title: String, text: String) {
            if (!running) return
            try { NotificationManagerCompat.from(ctx).notify(ID, build(ctx, title, text)) } catch (e: SecurityException) {}
        }

        fun stop(ctx: Context) {
            ctx.stopService(Intent(ctx, NavService::class.java))
        }
    }
}
