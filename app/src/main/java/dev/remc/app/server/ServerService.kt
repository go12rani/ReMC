package dev.remc.app.server

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.IBinder
import android.os.PowerManager

/** Foreground service: keeps the process alive and holds CPU + Wi-Fi locks while the server runs. */
class ServerService : Service() {
    private var wake: PowerManager.WakeLock? = null
    private var wifi: WifiManager.WifiLock? = null

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH, "remc 서버", NotificationManager.IMPORTANCE_LOW))
        val n = Notification.Builder(this, CH)
            .setContentTitle("ReMC").setContentText("마인크래프트 서버 실행 중 (정지하면 자동 종료)")
            .setSmallIcon(android.R.drawable.stat_sys_upload).setOngoing(true).build()
        startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)

        wake = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "remc:server").apply { acquire() }
        @Suppress("DEPRECATION")
        wifi = (applicationContext.getSystemService(WIFI_SERVICE) as WifiManager)
            .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "remc:wifi").apply { acquire() }
    }

    override fun onStartCommand(i: Intent?, f: Int, id: Int): Int {
        ServerManager.get(this).onStopped = { stopSelf() }
        // external access: run the playit agent while the server runs (no-op if not linked)
        val sm = ServerManager.get(this)
        dev.remc.app.playit.PlayitManager.get(this).startDaemon(Net.serverPort(sm.serverDir))
        return START_NOT_STICKY   // if Android kills us the server child is gone too; do not respawn an empty service
    }
    override fun onBind(i: Intent?): IBinder? = null

    override fun onDestroy() {
        ServerManager.get(this).onStopped = null
        dev.remc.app.playit.PlayitManager.get(this).stopDaemon()
        ServerManager.get(this).stop()
        wake?.release(); wifi?.release()
        super.onDestroy()
    }

    companion object { const val CH = "remc_server" }
}
