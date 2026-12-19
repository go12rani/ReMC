package dev.remc.app.server

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.IBinder
import android.os.PowerManager
import dev.remc.app.DashboardActivity
import dev.remc.app.web.WebPanel

/**
 * Foreground service: keeps the process alive and holds CPU + Wi-Fi locks while the server runs OR while the LAN web
 * panel is enabled (the panel must answer even when the server is off, to start it remotely). Stops itself when
 * neither needs it.
 */
class ServerService : Service() {
    private var wake: PowerManager.WakeLock? = null
    private var wifi: WifiManager.WifiLock? = null

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CH, "ReMC 서버", NotificationManager.IMPORTANCE_LOW))
        startForeground(1, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        wake = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "remc:server").apply { acquire() }
        @Suppress("DEPRECATION")
        wifi = (applicationContext.getSystemService(WIFI_SERVICE) as WifiManager)
            .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "remc:wifi").apply { acquire() }
    }

    private fun notification(): Notification {
        val mgr = ServerManager.get(this)
        val text = when {
            mgr.state != State.STOPPED -> "마인크래프트 서버 실행 중: ${mgr.current?.name ?: ""}"
            else -> "원격 제어판 켜짐 · 서버는 꺼져 있음"
        }
        val open = PendingIntent.getActivity(this, 0, Intent(this, DashboardActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CH).setContentTitle("ReMC").setContentText(text)
            .setSmallIcon(android.R.drawable.stat_sys_upload).setOngoing(true).setContentIntent(open).build()
    }

    override fun onStartCommand(i: Intent?, f: Int, id: Int): Int {
        val mgr = ServerManager.get(this)
        mgr.onChange = { update() }
        WebPanel.get(this).sync()
        update()
        // With the web panel on, a killed service should come back (it is the only way to reach the phone remotely).
        // Without it, respawning an empty service is pointless — the server child process died with us.
        return if (Settings.webEnabled(this)) START_STICKY else START_NOT_STICKY
    }

    /** Refreshes the notification, or stops the service when neither the server nor the web panel needs it. */
    private fun update() {
        if (ServerManager.get(this).state == State.STOPPED && !Settings.webEnabled(this)) { stopSelf(); return }
        getSystemService(NotificationManager::class.java).notify(1, notification())
    }

    override fun onBind(i: Intent?): IBinder? = null

    override fun onDestroy() {
        ServerManager.get(this).onChange = null
        WebPanel.get(this).stop()
        ServerManager.get(this).stop()
        wake?.release(); wifi?.release()
        super.onDestroy()
    }

    companion object {
        const val CH = "remc_server"
        /** Call after starting the server or toggling the web panel. */
        fun sync(ctx: Context) = ctx.startForegroundService(Intent(ctx, ServerService::class.java))
    }
}
