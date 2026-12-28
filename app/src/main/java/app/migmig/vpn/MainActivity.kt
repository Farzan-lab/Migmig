package app.migmig.vpn

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import app.migmig.vpn.VpnState.Phase

class MainActivity : Activity() {
    private lateinit var store: Store
    private lateinit var label: TextView
    private lateinit var title: TitleView
    private lateinit var button: ConnectButton
    private lateinit var status: TextView
    private lateinit var detail: TextView
    private lateinit var routes: TextView
    private lateinit var update: TextView
    private lateinit var always: TextView
    private lateinit var code: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = Store(this)
        setContentView(buildUi())
        if (savedInstanceState == null) handleShare(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleShare(intent)
    }

    override fun onStart() {
        super.onStart()
        dress(Look.next(store)) // new colors on every visit
        VpnState.listener = { render() }
        render()
    }

    override fun onStop() {
        VpnState.listener = null
        super.onStop()
    }

    // ---------- screen ----------

    private fun buildUi(): View {
        val root = FrameLayout(this).apply { setBackgroundColor(color(R.color.paper)) }

        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(20), dp(28), dp(20), dp(24))
        }
        root.addView(column, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))

        title = TitleView(this).apply { contentDescription = getString(R.string.app_name) }
        column.addView(title, wrap())
        column.addView(View(this), LinearLayout.LayoutParams(0, 0, 1f))
        // As large as the phone allows, also on small screens.
        val m = resources.displayMetrics
        val size = minOf((m.widthPixels * 0.62f).toInt(), (m.heightPixels * 0.35f).toInt(), dp(270))
        button = ConnectButton(this).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
        column.addView(button, LinearLayout.LayoutParams(MATCH_PARENT, size))
        label = plate(18f, true).apply {
            setTextColor(color(R.color.ink))
            background = GradientDrawable().apply {
                cornerRadius = dp(26).toFloat()
                setColor(color(R.color.lane))
            }
            minWidth = dp(168)
            minHeight = dp(52)
            isFocusable = true
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                onMainButton()
            }
        }
        status = plate(20f, true)
        column.addView(status, wrap().apply { topMargin = dp(16) })
        detail = plate(15f, false).apply { setTextColor(color(R.color.muted)) }
        column.addView(detail, wrap())
        column.addView(label, wrap().apply { topMargin = dp(18) })
        column.addView(View(this), LinearLayout.LayoutParams(0, 0, 1f))

        update = action(R.string.new_version) {
            store.profile?.app?.let { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(it.url))) }
        }.apply { setTextColor(color(R.color.link)) }
        column.addView(update, wrap())
        val row = LinearLayout(this)
        routes = action(R.string.choose_route) { chooseRoute() }
        row.addView(routes)
        always = action(R.string.always) { explainAlwaysOn() }
        row.addView(always)
        code = action(R.string.enter_code) { enterCode() }
        row.addView(code)
        column.addView(row, wrap())
        return root
    }

    private fun dress(look: Look) {
        title.paint(look)
        for (v in listOf(status, detail, routes, always, code)) v.setTextColor(look.text)
    }

    private fun render() {
        val phase = VpnState.phase
        val hasCode = store.profile != null

        val actionText = getString(if (!hasCode) R.string.paste_code else if (phase == Phase.OFF) R.string.connect else R.string.disconnect)
        label.text = actionText
        (label.background as GradientDrawable).setColor(color(if (phase == Phase.OFF) R.color.lane else R.color.quiet))
        title.racing = phase == Phase.CONNECTING || phase == Phase.RETRYING
        button.show(
            when (phase) {
                Phase.OFF -> ConnectButton.Mode.EMPTY
                Phase.CONNECTED -> ConnectButton.Mode.ON
                Phase.NO_NETWORK -> ConnectButton.Mode.WAIT
                else -> ConnectButton.Mode.RUN
            },
        )

        status.setText(
            when (phase) {
                Phase.OFF -> if (hasCode) R.string.off else R.string.welcome
                Phase.CONNECTING -> R.string.connecting
                Phase.CONNECTED -> R.string.connected
                Phase.RETRYING -> R.string.retrying
                Phase.NO_NETWORK -> R.string.no_network
            },
        )
        val text = when (phase) {
            Phase.OFF -> VpnState.error ?: getString(if (hasCode) R.string.off_hint else R.string.welcome_hint)
            Phase.CONNECTED -> getString(R.string.route_detail, VpnState.route, "%d".format(FA, VpnState.ping))
            Phase.RETRYING -> getString(R.string.retrying_hint)
            Phase.NO_NETWORK -> getString(R.string.no_network_hint)
            Phase.CONNECTING -> ""
        }
        detail.text = text
        detail.visibility = if (text.isEmpty()) View.INVISIBLE else View.VISIBLE
        for (v in listOf(routes, always, code)) v.visibility = if (hasCode) View.VISIBLE else View.GONE
        val installed = packageManager.getPackageInfo(packageName, 0).versionCode
        update.visibility = if ((store.profile?.app?.version ?: 0) > installed) View.VISIBLE else View.GONE
    }

    // ---------- actions ----------

    private fun onMainButton() {
        when {
            store.profile == null -> clipboardCode()?.let { confirmImport(it) } ?: enterCode()
            VpnState.phase != Phase.OFF -> MigVpnService.stop(this)
            else -> connect()
        }
    }

    private fun connect() {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(NOTIFY) != PackageManager.PERMISSION_GRANTED && !asked) {
            asked = true
            requestPermissions(arrayOf(NOTIFY), REQ_NOTIFY)
            return
        }
        val consent = VpnService.prepare(this)
        if (consent != null) startActivityForResult(consent, REQ_VPN) else MigVpnService.start(this)
    }

    // The notification is optional: connect whatever the answer was.
    override fun onRequestPermissionsResult(code: Int, permissions: Array<String>, results: IntArray) {
        if (code == REQ_NOTIFY) connect()
    }

    override fun onActivityResult(request: Int, result: Int, data: Intent?) {
        if (request != REQ_VPN) return
        if (result == RESULT_OK) MigVpnService.start(this) else toast(R.string.err_permission)
    }

    private fun enterCode() {
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            textDirection = View.TEXT_DIRECTION_LTR
            maxLines = 5
            setHint(R.string.code_hint)
            clipboardCode()?.let { setText(it) }
        }
        val box = FrameLayout(this).apply {
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(input)
        }
        AlertDialog.Builder(this).setTitle(R.string.enter_code).setView(box)
            .setPositiveButton(R.string.save) { _, _ -> import(input.text.toString()) }
            .setNegativeButton(R.string.cancel, null).show()
    }

    /** Telegram > Share > MigMig. Always asks, because a code decides whose server carries the traffic. */
    private fun handleShare(i: Intent?) {
        val text = i?.takeIf { it.action == Intent.ACTION_SEND }?.getStringExtra(Intent.EXTRA_TEXT) ?: return
        confirmImport(text)
    }

    private fun clipboardCode(): String? = getSystemService(ClipboardManager::class.java).primaryClip
        ?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString()?.takeIf { "migmig1." in it }

    private fun confirmImport(text: String) {
        AlertDialog.Builder(this).setTitle(R.string.import_title).setMessage(R.string.import_text)
            .setPositiveButton(R.string.save) { _, _ -> import(text) }
            .setNegativeButton(R.string.cancel, null).show()
    }

    private fun import(text: String) {
        val p = runCatching { Profile.fromInvite(text) }.getOrNull() ?: return toast(R.string.err_code)
        store.profile = p
        store.pinned = null
        store.forgetRoutes()
        store.lastUpdateCheck = 0
        render()
        connect() // no second tap needed
    }

    /** Android itself then restarts the VPN after a reboot or if the phone closes the app. */
    private fun explainAlwaysOn() {
        AlertDialog.Builder(this).setTitle(R.string.always).setMessage(R.string.always_text)
            .setPositiveButton(R.string.open_settings) { _, _ ->
                runCatching { startActivity(Intent("android.net.vpn.SETTINGS")) }
                    .onFailure { startActivity(Intent(Settings.ACTION_SETTINGS)) }
            }
            .setNegativeButton(R.string.cancel, null).show()
    }

    private fun chooseRoute() {
        val list = store.profile?.routes ?: return
        val names = (listOf(getString(R.string.auto)) + list.map { it.name }).toTypedArray()
        val current = list.indexOfFirst { it.id == store.pinned } + 1
        AlertDialog.Builder(this).setTitle(R.string.choose_route)
            .setSingleChoiceItems(names, current) { dialog, i ->
                store.pinned = if (i == 0) null else list[i - 1].id
                if (VpnState.phase != Phase.OFF) MigVpnService.start(this)
                dialog.dismiss()
            }.show()
    }

    // ---------- helpers ----------

    private fun plate(size: Float, bold: Boolean) = TextView(this).apply {
        textSize = size
        gravity = Gravity.CENTER
        setTextColor(color(R.color.ink))
        if (bold) typeface = Typeface.DEFAULT_BOLD
        setPadding(dp(12), dp(6), dp(12), dp(6))
    }

    private fun action(label: Int, onClick: () -> Unit) = plate(16f, false).apply {
        setText(label)
        minHeight = dp(48)
        isFocusable = true
        setPadding(dp(13), 0, dp(13), 0)
        setOnClickListener { onClick() }
    }

    private fun wrap() = LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT)
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun color(id: Int) = getColor(id)
    private fun toast(id: Int) = Toast.makeText(this, id, Toast.LENGTH_LONG).show()

    private companion object {
        const val REQ_VPN = 1
        const val REQ_NOTIFY = 2
        const val NOTIFY = "android.permission.POST_NOTIFICATIONS"
        val FA = java.util.Locale.forLanguageTag("fa-IR-u-nu-arabext")
        var asked = false
    }
}
