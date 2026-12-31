package com.trong.dspv2

import android.app.*
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.media.*
import android.media.audiofx.AudioEffect
import android.media.audiofx.DynamicsProcessing
import android.os.*
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

class DspV2Service : Service() {
    private lateinit var audioManager: AudioManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val fxLock = Any()
    private var globalDp: DynamicsProcessing? = null
    private val appSessions = LinkedHashMap<Int, DynamicsProcessing>()
    private var toneSessionId = -1

    @Volatile private var running = true
    @Volatile private var toneThread: Thread? = null

    private val volTick = object : Runnable {
        override fun run() {
            if (!running) return
            checkVolume(false)
            mainHandler.postDelayed(this, 600)
        }
    }

    private val devCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>?) { updateActiveDevice() }
        override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>?) { updateActiveDevice() }
    }

    private val sysReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                "android.media.VOLUME_CHANGED_ACTION" -> checkVolume(true)
                AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION -> {
                    val sid = intent.getIntExtra(AudioEffect.EXTRA_AUDIO_SESSION, -1)
                    if (sid > 0) attachSession(sid)
                }
                AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION -> {
                    val sid = intent.getIntExtra(AudioEffect.EXTRA_AUDIO_SESSION, -1)
                    if (sid > 0) detachSession(sid)
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        DspV2Store.init(applicationContext)
        startNotif()

        val filter = IntentFilter().apply {
            addAction("android.media.VOLUME_CHANGED_ACTION")
            addAction(AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION)
            addAction(AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION)
        }
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(sysReceiver, filter, Context.RECEIVER_EXPORTED)
        else @Suppress("DEPRECATION") registerReceiver(sysReceiver, filter)

        audioManager.registerAudioDeviceCallback(devCallback, mainHandler)
        updateActiveDevice()
        checkVolume(false)

        DspV2Store.onChanged = {
            applyAll()
            updateToneState()
        }
        applyAll()
        mainHandler.postDelayed(volTick, 600)
    }

    private fun startNotif() {
        val chId = "trong_dsp_v2_ch"
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(NotificationChannel(chId, "Trọng Dsp V2", NotificationManager.IMPORTANCE_LOW))
        val pi = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(this, chId)
            .setContentTitle("Trọng Dsp V2 đang chạy nền")
            .setContentText("Beosonic • Active Volume • Phân kênh L/R tự do")
            .setSmallIcon(android.R.drawable.ic_lock_silent_mode_off)
            .setContentIntent(pi).setOngoing(true).build()
        if (Build.VERSION.SDK_INT >= 29) startForeground(2, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        else startForeground(2, n)
    }

    private fun updateActiveDevice() {
        try {
            val outs = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            var best: AudioDeviceInfo? = null
            var prio = -1
            for (d in outs) {
                val p = when (d.type) {
                    AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                    AudioDeviceInfo.TYPE_BLE_HEADSET,
                    AudioDeviceInfo.TYPE_BLE_SPEAKER -> 3
                    AudioDeviceInfo.TYPE_USB_HEADSET,
                    AudioDeviceInfo.TYPE_USB_DEVICE,
                    AudioDeviceInfo.TYPE_WIRED_HEADSET,
                    AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> 2
                    AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> 1
                    else -> 0
                }
                if (p > prio) { prio = p; best = d }
            }
            if (best != null) {
                val rawName = best.productName?.toString()?.trim().orEmpty()
                val label = when (prio) {
                    3 -> "BT: " + (if (rawName.isNotEmpty()) rawName else "Thiết bị Bluetooth")
                    2 -> if (rawName.isNotEmpty()) "Dây/USB: $rawName" else "Tai nghe dây / DAC"
                    else -> "Loa điện thoại"
                }
                val key = when (prio) {
                    3 -> "BT_${rawName.ifEmpty { "GENERIC" }}"
                    2 -> "WIRED_${rawName.ifEmpty { "JACK" }}"
                    else -> "BUILTIN"
                }
                DspV2Store.onDeviceChanged(applicationContext, key, label)
            }
        } catch (_: Exception) {}
    }

    private fun checkVolume(force: Boolean) {
        try {
            val cur = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
            val max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
            val pct = (cur * 100) / max
            if (pct != DspV2Store.volPct || force) {
                DspV2Store.volPct = pct
                if (DspV2Store.getSnapshot().activeVol == 1) applyAll()
            }
        } catch (_: Exception) {}
    }

    private fun buildDpConfig(): DynamicsProcessing.Config {
        return DynamicsProcessing.Config.Builder(
            DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION,
            2,
            true, 32,
            true, 4,
            true, 32,
            true
        ).build()
    }

    private fun ensureGlobalDp(): DynamicsProcessing? {
        globalDp?.let { return it }
        return try {
            val dp = DynamicsProcessing(1000, 0, buildDpConfig())
            globalDp = dp
            dp
        } catch (e: Exception) {
            DspV2Store.dspStatus = "Lỗi Global: chuyển sang chế độ Theo App"
            null
        }
    }

    private fun attachSession(sid: Int) {
        synchronized(fxLock) {
            if (appSessions.containsKey(sid)) return
            try {
                val dp = DynamicsProcessing(1000, sid, buildDpConfig())
                appSessions[sid] = dp
            } catch (_: Exception) {}
        }
        applyAll()
    }

    private fun detachSession(sid: Int) {
        synchronized(fxLock) {
            appSessions.remove(sid)?.let { try { it.release() } catch (_: Exception) {} }
        }
        applyAll()
    }

    private fun pushConfig(dp: DynamicsProcessing, c: DspV2Cfg, pre32: FloatArray, pL: FloatArray, mL: Boolean, pR: FloatArray, mR: Boolean) {
        try {
            if (c.bypass == 1) {
                dp.setEnabled(false)
                return
            }
            dp.setInputGainAllChannelsTo(c.pre.toFloat())

            val preEq = DynamicsProcessing.Eq(true, true, 32)
            for (i in 0 until 32) preEq.setBand(i, DynamicsProcessing.EqBand(true, DspV2Store.CUT32[i], pre32[i]))
            dp.setPreEqByChannelIndex(0, preEq)
            dp.setPreEqByChannelIndex(1, preEq)

            val mbc = DynamicsProcessing.Mbc(true, c.mbcOn == 1, 4)
            val amt = intArrayOf(c.mbcSub, c.mbcBass, c.mbcMid, c.mbcHigh)
            val atks = floatArrayOf(15f, 10f, 6f, 3f)
            val rels = floatArrayOf(120f, 90f, 70f, 50f)
            val byBoost = (c.by / 100f).coerceIn(-0.4f, 0.5f)
            for (b in 0 until 4) {
                val raw = (amt[b] / 100f + if (b <= 1) byBoost * 0.45f else 0f).coerceIn(0f, 1f)
                val ratio = 1f + raw * 3.8f
                val thr = -4f - raw * 22f
                val makeup = raw * 2.2f
                mbc.setBand(
                    b,
                    DynamicsProcessing.MbcBand(
                        c.mbcOn == 1 && raw > 0.02f,
                        DspV2Store.MBC4[b],
                        atks[b], rels[b],
                        ratio, thr, 6f, -90f, 1f, 0f, makeup
                    )
                )
            }
            dp.setMbcByChannelIndex(0, mbc)
            dp.setMbcByChannelIndex(1, mbc)

            val eqL = DynamicsProcessing.Eq(true, true, 32)
            val eqR = DynamicsProcessing.Eq(true, true, 32)
            for (i in 0 until 32) {
                eqL.setBand(i, DynamicsProcessing.EqBand(true, DspV2Store.CUT32[i], pL[i]))
                eqR.setBand(i, DynamicsProcessing.EqBand(true, DspV2Store.CUT32[i], pR[i]))
            }
            dp.setPostEqByChannelIndex(0, eqL)
            dp.setPostEqByChannelIndex(1, eqR)

            val limL = DynamicsProcessing.Limiter(
                true, mL || c.limOn == 1, 0,
                1f, c.limRel.toFloat(), 10f,
                if (mL) -1f else c.limThr.toFloat(),
                if (mL) -48f else 0f
            )
            val limR = DynamicsProcessing.Limiter(
                true, mR || c.limOn == 1, 0,
                1f, c.limRel.toFloat(), 10f,
                if (mR) -1f else c.limThr.toFloat(),
                if (mR) -48f else 0f
            )
            dp.setLimiterByChannelIndex(0, limL)
            dp.setLimiterByChannelIndex(1, limR)
            dp.setEnabled(true)
        } catch (_: Exception) {}
    }

    private fun applyAll() {
        val c = DspV2Store.getSnapshot()
        val pre32 = DspV2Store.calcPreEq32(c, DspV2Store.volPct)
        val (pL, mL) = DspV2Store.calcPostEq32(c, 0)
        val (pR, mR) = DspV2Store.calcPostEq32(c, 1)

        synchronized(fxLock) {
            if (c.attachMode == 0) {
                val dp = ensureGlobalDp()
                if (dp != null) {
                    pushConfig(dp, c, pre32, pL, mL, pR, mR)
                    DspV2Store.dspStatus = if (c.bypass == 1) "ĐANG TẮT (BYPASS)" else "ĐANG CHẠY • Toàn hệ thống"
                }
                for ((_, sdp) in appSessions) try { sdp.setEnabled(false) } catch (_: Exception) {}
            } else {
                globalDp?.let { try { it.setEnabled(false) } catch (_: Exception) {} }
                var cnt = 0
                for ((_, sdp) in appSessions) {
                    pushConfig(sdp, c, pre32, pL, mL, pR, mR)
                    cnt++
                }
                DspV2Store.dspStatus = when {
                    c.bypass == 1 -> "ĐANG TẮT (BYPASS)"
                    cnt > 0 -> "ĐANG CHẠY • Bắt $cnt ứng dụng"
                    else -> "Đang chờ app nhạc phát..."
                }
            }
        }
    }

    private fun updateToneState() {
        if (DspV2Store.testMode > 0) {
            if (toneThread == null || !toneThread!!.isAlive) {
                toneThread = Thread { runToneLoop() }.also { it.start() }
            }
        }
    }

    private fun runToneLoop() {
        val sr = 44100
        val minBuf = AudioTrack.getMinBufferSize(sr, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT)
        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(sr)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                    .build()
            )
            .setBufferSizeInBytes(minBuf.coerceAtLeast(4096))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()

        toneSessionId = track.audioSessionId
        attachSession(toneSessionId)
        track.play()

        val buf = ShortArray(512)
        var ph = 0.0; var swF = 35.0
        var b0 = 0f; var b1 = 0f; var b2 = 0f; var b3 = 0f; var b4 = 0f; var b5 = 0f; var b6 = 0f

        try {
            while (running && DspV2Store.testMode > 0) {
                val tm = DspV2Store.testMode
                val tf = DspV2Store.testFreq.toDouble()
                val ch = DspV2Store.testCh
                for (i in 0 until 256) {
                    val s = when (tm) {
                        1 -> {
                            ph += 2.0 * PI * tf / sr
                            if (ph > 2.0 * PI) ph -= 2.0 * PI
                            (sin(ph) * 0.35).toFloat()
                        }
                        2 -> {
                            val w = Random.nextFloat() * 2f - 1f
                            b0=0.99886f*b0+w*0.0555179f; b1=0.99332f*b1+w*0.0750759f; b2=0.96900f*b2+w*0.1538520f
                            b3=0.86650f*b3+w*0.3104856f; b4=0.55000f*b4+w*0.5329522f; b5=-0.7616f*b5-w*0.0168980f
                            val o = (b0+b1+b2+b3+b4+b5+b6+w*0.5362f)*0.08f; b6=w*0.115926f; o
                        }
                        else -> {
                            swF *= 1.000018
                            if (swF > 8000.0) swF = 35.0
                            ph += 2.0 * PI * swF / sr
                            if (ph > 2.0 * PI) ph -= 2.0 * PI
                            (sin(ph) * 0.32).toFloat()
                        }
                    }
                    val v = (s * 32767f).toInt().coerceIn(-32768, 32767).toShort()
                    buf[i * 2]     = if (ch == 2) 0.toShort() else v
                    buf[i * 2 + 1] = if (ch == 1) 0.toShort() else v
                }
                track.write(buf, 0, buf.size)
            }
        } catch (_: Exception) {
        } finally {
            try { track.stop(); track.release() } catch (_: Exception) {}
            detachSession(toneSessionId)
            toneSessionId = -1
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onDestroy() {
        running = false
        mainHandler.removeCallbacks(volTick)
        try { unregisterReceiver(sysReceiver) } catch (_: Exception) {}
        try { audioManager.unregisterAudioDeviceCallback(devCallback) } catch (_: Exception) {}
        synchronized(fxLock) {
            try { globalDp?.release() } catch (_: Exception) {}
            for ((_, dp) in appSessions) try { dp.release() } catch (_: Exception) {}
            appSessions.clear()
        }
        super.onDestroy()
    }
}
