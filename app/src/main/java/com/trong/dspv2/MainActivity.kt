package com.trong.dspv2

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView

class MainActivity : Activity() {
    private lateinit var web: WebView
    private var pendingMeasure = false

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.parseColor("#0b0e14")

        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 101)
        }
        startForegroundService(Intent(this, DspV2Service::class.java))

        web = WebView(this).apply {
            setBackgroundColor(Color.parseColor("#0b0e14"))
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = true
            webChromeClient = WebChromeClient()
            addJavascriptInterface(JsBridge(), "DspV2")
            loadUrl("file:///android_asset/ui.html")
        }
        setContentView(web)
    }

    override fun onRequestPermissionsResult(req: Int, perms: Array<out String>, res: IntArray) {
        super.onRequestPermissionsResult(req, perms, res)
        if (req == 102 && pendingMeasure) {
            pendingMeasure = false
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                RoomAutoTune.start(applicationContext)
            } else {
                DspV2Store.calMsg = "Bạn đã từ chối quyền Micro — vào Cài đặt app để cấp quyền!"
            }
            web.post { web.evaluateJavascript("sync()", null) }
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() { moveTaskToBack(true) }

    inner class JsBridge {
        @JavascriptInterface fun getState(): String = DspV2Store.getStateJson()
        @JavascriptInterface fun setParam(k: String, v: String) { DspV2Store.setParam(k, v) }
        @JavascriptInterface fun swapLR() { DspV2Store.swapLR() }
        @JavascriptInterface fun loadP(i: Int) { DspV2Store.loadPreset(applicationContext, i) }
        @JavascriptInterface fun saveP(i: Int) { DspV2Store.savePreset(applicationContext, i) }
        @JavascriptInterface fun bindDev(p: Int) { DspV2Store.bindCurrentDevice(applicationContext, p) }
        @JavascriptInterface fun unbindDev(k: String) { DspV2Store.unbindDevice(applicationContext, k) }
        @JavascriptInterface fun startCal() {
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                pendingMeasure = true
                runOnUiThread { requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 102) }
            } else {
                RoomAutoTune.start(applicationContext)
            }
        }
        @JavascriptInterface fun stopCal() { RoomAutoTune.stop() }
        @JavascriptInterface fun clearCal() { DspV2Store.clearCalibration() }
    }
}
