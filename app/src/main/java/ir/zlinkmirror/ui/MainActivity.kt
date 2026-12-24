package ir.zlinkmirror.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.provider.Settings
import android.text.method.ScrollingMovementMethod
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import ir.zlinkmirror.R
import ir.zlinkmirror.discovery.ReceiverScanner
import ir.zlinkmirror.touch.ZLinkTouchService
import ir.zlinkmirror.util.AppLog
import ir.zlinkmirror.util.Prefs
import ir.zlinkmirror.video.MirrorService
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private companion object {
        const val REQ_MEDIA_PROJECTION = 5001
    }

    private lateinit var prefs: Prefs
    private lateinit var tvStatus: TextView
    private lateinit var tvReceiver: TextView
    private lateinit var tvTouchState: TextView
    private lateinit var tvLog: TextView
    private lateinit var etIp: EditText

    private val logListener: (String) -> Unit = { text ->
        runOnUiThread { tvLog.text = text }
    }

    override fun attachBaseContext(newBase: Context) {
        val lang = Prefs(newBase).lang
        val locale = Locale(lang)
        Locale.setDefault(locale)
        val cfg = Configuration(newBase.resources.configuration)
        cfg.setLocale(locale)
        cfg.setLayoutDirection(locale)
        super.attachBaseContext(newBase.createConfigurationContext(cfg))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        setContentView(R.layout.activity_main)

        tvStatus = findViewById(R.id.tvStatus)
        tvReceiver = findViewById(R.id.tvReceiver)
        tvTouchState = findViewById(R.id.tvTouchState)
        tvLog = findViewById(R.id.tvLog)
        tvLog.movementMethod = ScrollingMovementMethod()
        etIp = findViewById(R.id.etIp)
        etIp.setText(prefs.receiverIp)

        findViewById<Button>(R.id.btnLang).setOnClickListener {
            prefs.lang = if (prefs.lang == "fa") "en" else "fa"
            recreate()
        }

        findViewById<Button>(R.id.btnScan).setOnClickListener {
            val btn = it as Button
            btn.isEnabled = false
            AppLog.add("Scanning hotspot/LAN for port 6767 ...")
            Thread {
                val found = ReceiverScanner.discover(etIp.text.toString().trim())
                runOnUiThread {
                    btn.isEnabled = true
                    if (found != null) {
                        etIp.setText(found)
                        prefs.receiverIp = found
                    }
                }
            }.start()
        }

        findViewById<Button>(R.id.btnConnect).setOnClickListener {
            val ip = etIp.text.toString().trim()
            if (ip.isEmpty()) return@setOnClickListener
            prefs.receiverIp = ip
            val mgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            @Suppress("DEPRECATION")
            startActivityForResult(mgr.createScreenCaptureIntent(), REQ_MEDIA_PROJECTION)
        }

        findViewById<Button>(R.id.btnDisconnect).setOnClickListener {
            startService(Intent(this, MirrorService::class.java).apply {
                action = MirrorService.ACTION_STOP
            })
        }

        findViewById<Button>(R.id.btnNeshan).setOnClickListener { launchNeshan() }

        findViewById<Button>(R.id.btnTouchPerm).setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        findViewById<Button>(R.id.btnClearLog).setOnClickListener { AppLog.clear() }

        val swReconnect = findViewById<Switch>(R.id.swReconnect)
        swReconnect.isChecked = prefs.autoReconnect
        swReconnect.setOnCheckedChangeListener { _, isChecked -> prefs.autoReconnect = isChecked }

        setupSpinners()

        MirrorService.uiCallback = { refreshUi() }
        AppLog.subscribe(logListener)
        refreshUi()
    }

    override fun onResume() {
        super.onResume()
        refreshUi()
    }

    override fun onDestroy() {
        MirrorService.uiCallback = null
        AppLog.unsubscribe(logListener)
        super.onDestroy()
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_MEDIA_PROJECTION && resultCode == Activity.RESULT_OK && data != null) {
            val intent = Intent(this, MirrorService::class.java).apply {
                action = MirrorService.ACTION_START
                putExtra(MirrorService.EXTRA_IP, prefs.receiverIp)
                putExtra(MirrorService.EXTRA_RESULT_CODE, resultCode)
                putExtra(MirrorService.EXTRA_RESULT_DATA, data)
            }
            startForegroundService(intent)
        }
    }

    private fun setupSpinners() {
        val spRes = findViewById<Spinner>(R.id.spResolution)
        spRes.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            arrayOf("960 x 640 (Default)", "1280 x 720 (Monitor)", "1024 x 592 (Wide)")
        )
        spRes.setSelection(prefs.resolutionIndex)
        spRes.onItemSelectedListener = simpleSelect { prefs.resolutionIndex = it }

        val spFps = findViewById<Spinner>(R.id.spFps)
        spFps.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            arrayOf("20 FPS", "24 FPS (Recommended)", "30 FPS")
        )
        spFps.setSelection(prefs.fpsIndex)
        spFps.onItemSelectedListener = simpleSelect { prefs.fpsIndex = it }

        val spTouch = findViewById<Spinner>(R.id.spTouchMode)
        spTouch.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            arrayOf("Direct", "Rotate 90 CW", "Rotate 90 CCW")
        )
        spTouch.setSelection(prefs.touchMode)
        spTouch.onItemSelectedListener = simpleSelect { prefs.touchMode = it }
    }

    private fun simpleSelect(onPick: (Int) -> Unit) = object : AdapterView.OnItemSelectedListener {
        override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) = onPick(pos)
        override fun onNothingSelected(parent: AdapterView<*>?) {}
    }

    private fun refreshUi() {
        val st = MirrorService.currentState
        tvStatus.text = "${getString(R.string.status_label)}: $st | frames=${MirrorService.frameCount}"
        val info = MirrorService.receiverInfo
        val disp = MirrorService.receiverDisplay
        tvReceiver.text = if (info != null) {
            "${getString(R.string.receiver_info_label)}: ${info.fullId} (${info.model}) ${disp?.let { "${it.width}x${it.height}" } ?: ""}"
        } else {
            "${getString(R.string.receiver_info_label)}: -"
        }
        val touchOn = ZLinkTouchService.instance != null
        tvTouchState.text = getString(if (touchOn) R.string.touch_enabled else R.string.touch_disabled)
    }

    private fun launchNeshan() {
        val knownPkg = "org.rajman.neshan.traffic.tehran.navigator"
        val pm = packageManager
        val direct = pm.getLaunchIntentForPackage(knownPkg)
        if (direct != null) {
            startActivity(direct)
            return
        }
        val main = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val match = pm.queryIntentActivities(main, 0).firstOrNull {
            val pkg = it.activityInfo.packageName.lowercase(Locale.US)
            val label = it.loadLabel(pm).toString().lowercase(Locale.US)
            pkg.contains("neshan") || label.contains("neshan") || label.contains("نشان")
        }
        if (match != null) {
            pm.getLaunchIntentForPackage(match.activityInfo.packageName)?.let { startActivity(it) }
        } else {
            Toast.makeText(this, R.string.neshan_missing, Toast.LENGTH_SHORT).show()
        }
    }
}