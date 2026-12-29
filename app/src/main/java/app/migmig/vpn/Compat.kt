package app.migmig.vpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.VpnService
import android.os.Build
import android.service.quicksettings.TileService

/** Calls that depend on the Android version, kept in one place. */
object Compat {
    private const val CHANNEL = "vpn"

    fun notification(c: Context): Notification.Builder {
        c.getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, c.getString(R.string.channel), NotificationManager.IMPORTANCE_LOW),
        )
        return Notification.Builder(c, CHANNEL).apply {
            // Otherwise Android 12 and later may show it only after ten seconds.
            if (Build.VERSION.SDK_INT >= 31) setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        }
    }

    fun foreground(s: Service, id: Int, n: Notification) {
        if (Build.VERSION.SDK_INT >= 34) s.startForeground(id, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else s.startForeground(id, n)
    }

    fun startService(c: Context, i: Intent) {
        c.startForegroundService(i)
    }

    fun openFromTile(t: TileService, i: Intent) {
        if (Build.VERSION.SDK_INT >= 34)
            t.startActivityAndCollapse(PendingIntent.getActivity(t, 2, i, PendingIntent.FLAG_IMMUTABLE))
        else @Suppress("DEPRECATION") t.startActivityAndCollapse(i)
    }

    fun notMetered(b: VpnService.Builder) {
        if (Build.VERSION.SDK_INT >= 29) b.setMetered(false)
    }

    fun watchDefaultNetwork(cm: ConnectivityManager, cb: ConnectivityManager.NetworkCallback) =
        cm.registerDefaultNetworkCallback(cb)
}
