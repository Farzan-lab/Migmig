package app.migmig.vpn

import android.os.Handler
import android.os.Looper

/** Current connection state, shared between the service and the screen (same process). */
object VpnState {
    enum class Phase { OFF, CONNECTING, CONNECTED, RETRYING, NO_NETWORK }

    @Volatile var phase = Phase.OFF
        private set
    @Volatile var route = ""
        private set
    @Volatile var ping = 0L
        private set
    @Volatile var error: String? = null
        private set

    private val main = Handler(Looper.getMainLooper())
    var listener: (() -> Unit)? = null
    var tileListener: (() -> Unit)? = null

    fun set(phase: Phase, route: String = "", ping: Long = 0, error: String? = null) {
        this.phase = phase
        this.route = route
        this.ping = ping
        this.error = error
        main.post {
            listener?.invoke()
            tileListener?.invoke()
        }
    }
}
