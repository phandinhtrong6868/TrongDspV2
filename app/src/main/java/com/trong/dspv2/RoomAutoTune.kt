package com.trong.dspv2

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.*
import kotlin.math.*
import kotlin.random.Random

object RoomAutoTune {
    private const val SR = 44100
    private const val FFT_N = 4096
    @Volatile private var cancelReq = false
    @Volatile private var worker: Thread? = null

    fun stop() {
        cancelReq = true
    }

    fun start(ctx: Context) {
        if (DspV2Store.calBusy == 1) return
        if (ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            DspV2Store.calMsg = "Chưa có quyền Micro — hãy cấp quyền rồi bấm lại!"
            return
        }
        cancelReq = false
        DspV2Store.calBusy = 1
        DspV2Store.calProg = 5
        DspV2Store.calMsg = "Đang chuẩn bị đo..."
        worker = Thread { runMeasure() }.also { it.start() }
    }

    @SuppressLint("MissingPermission")
    private fun openRecorder(bufBytes: Int): AudioRecord? {
        val sources = intArrayOf(
            MediaRecorder.AudioSource.UNPROCESSED,
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            MediaRecorder.AudioSource.MIC
        )
        val fmt = AudioFormat.Builder()
            .setSampleRate(SR)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
            .build()
        for (src in sources) {
            try {
                val r = AudioRecord.Builder()
                    .setAudioSource(src)
                    .setAudioFormat(fmt)
                    .setBufferSizeInBytes(bufBytes)
                    .build()
                if (r.state == AudioRecord.STATE_INITIALIZED) return r
                r.release()
            } catch (_: Exception) {}
        }
        return null
    }

    private fun runMeasure() {
        val snap = DspV2Store.getSnapshot()
        val playMode = snap.calPlay // 0: Stereo L->R | 1: Mono | 2: 2-Way Active
        DspV2Store.testMode = 0
        DspV2Store.measuringMode = if (playMode == 2 && snap.chMode == 1) 2 else 1
        DspV2Store.onChanged?.invoke()

        val minRec = AudioRecord.getMinBufferSize(SR, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = openRecorder(max(minRec * 2, FFT_N * 4))
        if (rec == null) {
            finishError("Không mở được Micro điện thoại!")
            return
        }

        val minTrk = AudioTrack.getMinBufferSize(SR, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT)
        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(SR)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                    .build()
            )
            .setBufferSizeInBytes(max(minTrk, 8192))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()

        val sid = track.audioSessionId
        if (DspV2Store.measuringMode == 2) DspV2Store.onAttachMeasureSession?.invoke(sid, true)

        @Volatile var playCh = 0 // 0: im lang | 1: L | 2: R | 3: Ca 2
        @Volatile var playAlive = true
        val playThread = Thread {
            val buf = ShortArray(1024)
            var b0 = 0f; var b1 = 0f; var b2 = 0f; var b3 = 0f; var b4 = 0f; var b5 = 0f; var b6 = 0f
            try {
                track.play()
                while (playAlive && !cancelReq) {
                    val ch = playCh
                    if (ch == 0) {
                        buf.fill(0)
                    } else {
                        for (i in 0 until 512) {
                            val w = Random.nextFloat() * 2f - 1f
                            b0 = 0.99886f * b0 + w * 0.0555179f
                            b1 = 0.99332f * b1 + w * 0.0750759f
                            b2 = 0.96900f * b2 + w * 0.1538520f
                            b3 = 0.86650f * b3 + w * 0.3104856f
                            b4 = 0.55000f * b4 + w * 0.5329522f
                            b5 = -0.7616f * b5 - w * 0.0168980f
                            val o = (b0 + b1 + b2 + b3 + b4 + b5 + b6 + w * 0.5362f) * 0.075f
                            b6 = w * 0.115926f
                            val v = (o * 32767f).toInt().coerceIn(-32768, 32767).toShort()
                            buf[i * 2] = if (ch == 1 || ch == 3) v else 0.toShort()
                            buf[i * 2 + 1] = if (ch == 2 || ch == 3) v else 0.toShort()
                        }
                    }
                    track.write(buf, 0, buf.size)
                }
            } catch (_: Exception) {}
        }.also { it.start() }

        try {
            rec.startRecording()
            Thread.sleep(250)

            // Buoc 1: Do tieng on nen 1.2s
            DspV2Store.calMsg = "Giữ im lặng 1 giây để đo độ ồn phòng..."
            DspV2Store.calProg = 12
            val noiseDb = measureRmsDb(rec, 1100)
            if (cancelReq) { finishError("Đã hủy đo."); return }

            if (playMode == 1) {
                DspV2Store.calMsg = "Đang đo loa (Mono) — Vẫy chậm ĐT hình số 8..."
                playCh = 3
                val (spec, sigDb) = captureSpectrum(rec, 6200, 18, 92)
                playCh = 0
                if (cancelReq) { finishError("Đã hủy đo."); return }
                if (sigDb < -52.0 || sigDb - noiseDb < 5.0) {
                    finishError("Loa quá nhỏ hoặc phòng ồn (${sigDb.toInt()}dB). Mở loa to hơn rồi đo lại!")
                    return
                }
                val norm = normalizeSpec(spec, 300.0, 2500.0).first
                DspV2Store.commitMeasurement(norm, norm.copyOf(), null, null, "Đo xong (Mono)! Chọn gu nghe bên dưới.")
            } else {
                val lblL = if (playMode == 2) "kênh Trái (L)" else "loa Trái (L)"
                val lblR = if (playMode == 2) "kênh Phải (R)" else "loa Phải (R)"
                DspV2Store.calMsg = "Đang đo $lblL — Vẫy chậm ĐT quanh chỗ ngồi..."
                playCh = 1
                val (specL, sigL) = captureSpectrum(rec, 5000, 18, 52)
                playCh = 0
                if (cancelReq) { finishError("Đã hủy đo."); return }

                DspV2Store.calMsg = "Chuyển sang đo $lblR..."
                DspV2Store.calProg = 55
                Thread.sleep(550)

                DspV2Store.calMsg = "Đang đo $lblR — Tiếp tục vẫy chậm ĐT..."
                playCh = 2
                val (specR, sigR) = captureSpectrum(rec, 5000, 58, 94)
                playCh = 0
                if (cancelReq) { finishError("Đã hủy đo."); return }

                if (max(sigL, sigR) < -52.0 || max(sigL, sigR) - noiseDb < 5.0) {
                    finishError("Tín hiệu thu quá nhỏ (${max(sigL, sigR).toInt()}dB). Mở loa to hơn rồi đo lại!")
                    return
                }

                if (playMode == 2 && snap.chMode == 1) {
                    val (nL, refL) = normalizeSpec(specL, snap.hpL.toDouble(), snap.lpL.toDouble())
                    val (nR, refR) = normalizeSpec(specR, snap.hpR.toDouble(), snap.lpR.toDouble())
                    val diff = (refL - refR).coerceIn(-6.0, 6.0)
                    val gL = if (diff > 0.8) (-diff).roundToInt().coerceIn(-6, 0) else 0
                    val gR = if (diff < -0.8) diff.roundToInt().coerceIn(-6, 0) else 0
                    DspV2Store.commitMeasurement(nL, nR, gL, gR, "Đo xong 2-Way! Đã tự cân Gain L/R & gọt ù.")
                } else {
                    val (_, refL) = normalizeSpec(specL, 300.0, 2500.0)
                    val (_, refR) = normalizeSpec(specR, 300.0, 2500.0)
                    val midRef = (refL + refR) * 0.5
                    val nL = FloatArray(32) { i -> (specL[i] - midRef).toFloat().coerceIn(-28f, 24f) }
                    val nR = FloatArray(32) { i -> (specR[i] - midRef).toFloat().coerceIn(-28f, 24f) }
                    DspV2Store.commitMeasurement(nL, nR, null, null, "Đo xong Stereo (L & R)! Đã tự cân 2 bên.")
                }
            }
        } catch (e: Exception) {
            finishError("Lỗi đo: ${e.message ?: "không rõ"}")
        } finally {
            playCh = 0; playAlive = false
            try { playThread.join(600) } catch (_: Exception) {}
            try { rec.stop(); rec.release() } catch (_: Exception) {}
            try { track.stop(); track.release() } catch (_: Exception) {}
            if (DspV2Store.measuringMode == 2) DspV2Store.onAttachMeasureSession?.invoke(sid, false)
            DspV2Store.measuringMode = 0
            DspV2Store.calBusy = 0
            DspV2Store.onChanged?.invoke()
        }
    }

    private fun finishError(msg: String) {
        DspV2Store.measuringMode = 0
        DspV2Store.calBusy = 0
        DspV2Store.calProg = 0
        DspV2Store.calMsg = msg
        DspV2Store.onChanged?.invoke()
    }

    private fun measureRmsDb(rec: AudioRecord, durMs: Long): Double {
        val buf = ShortArray(2048)
        val tEnd = System.currentTimeMillis() + durMs
        var sumSq = 0.0; var cnt = 0L
        while (!cancelReq && System.currentTimeMillis() < tEnd) {
            val n = rec.read(buf, 0, buf.size)
            if (n > 0) {
                for (i in 0 until n) {
                    val v = buf[i] / 32768.0
                    sumSq += v * v
                }
                cnt += n
            }
        }
        return 10.0 * log10((sumSq / max(1L, cnt)) + 1e-12)
    }

    private fun captureSpectrum(rec: AudioRecord, durMs: Long, pStart: Int, pEnd: Int): Pair<DoubleArray, Double> {
        val pcm = ShortArray(FFT_N)
        val re = DoubleArray(FFT_N); val im = DoubleArray(FFT_N)
        val hann = DoubleArray(FFT_N) { i -> 0.5 * (1.0 - cos(2.0 * PI * i / (FFT_N - 1))) }
        val acc = DoubleArray(32)
        val sumInvF = DoubleArray(32)
        val df = SR.toDouble() / FFT_N
        val binBand = IntArray(FFT_N / 2) { -1 }
        for (k in 1 until FFT_N / 2) {
            val f = k * df
            var b = 31
            for (i in 0 until 32) if (f <= DspV2Store.CUT32[i]) { b = i; break }
            binBand[k] = b
            sumInvF[b] += 1.0 / f
        }

        // Bo 0.4s dau cho am thanh on dinh
        val t0 = System.currentTimeMillis()
        while (!cancelReq && System.currentTimeMillis() - t0 < 400) rec.read(pcm, 0, 1024)

        val tStart = System.currentTimeMillis()
        var frames = 0; var sumSq = 0.0; var samples = 0L
        while (!cancelReq && System.currentTimeMillis() - tStart < durMs) {
            var got = 0
            while (got < FFT_N && !cancelReq) {
                val r = rec.read(pcm, got, FFT_N - got)
                if (r <= 0) break
                got += r
            }
            if (got < FFT_N) break
            for (i in 0 until FFT_N) {
                val v = pcm[i] / 32768.0
                sumSq += v * v
                re[i] = v * hann[i]; im[i] = 0.0
            }
            samples += FFT_N
            fft(re, im)
            for (k in 1 until FFT_N / 2) {
                val b = binBand[k]
                if (b >= 0) acc[b] += re[k] * re[k] + im[k] * im[k]
            }
            frames++
            val frac = ((System.currentTimeMillis() - tStart).toDouble() / durMs).coerceIn(0.0, 1.0)
            DspV2Store.calProg = pStart + ((pEnd - pStart) * frac).toInt()
        }

        val outDb = DoubleArray(32)
        for (i in 0 until 32) {
            val pwr = acc[i] / (max(1, frames) * max(1e-9, sumInvF[i]))
            var db = 10.0 * log10(pwr + 1e-12)
            // Bu nhe sai so tu nhien cua mic MEMS dien thoai duoi 110Hz
            val f = DspV2Store.CTR32[i]
            if (f < 110.0) db += (2.8 * (ln(110.0 / f) / ln(2.0))).coerceAtMost(5.0)
            outDb[i] = db
        }
        val rmsDb = 10.0 * log10((sumSq / max(1L, samples)) + 1e-12)
        return outDb to rmsDb
    }

    private fun normalizeSpec(spec: DoubleArray, fLo: Double, fHi: Double): Pair<FloatArray, Double> {
        val lo = max(25.0, min(fLo, fHi - 20.0))
        val hi = max(lo + 40.0, fHi)
        var sum = 0.0; var cnt = 0
        for (i in 0 until 32) {
            val f = DspV2Store.CTR32[i]
            if (f in lo..hi) { sum += spec[i]; cnt++ }
        }
        val ref = if (cnt > 0) sum / cnt else spec[15]
        val norm = FloatArray(32) { i -> (spec[i] - ref).toFloat().coerceIn(-28f, 24f) }
        return norm to ref
    }

    private fun fft(re: DoubleArray, im: DoubleArray) {
        val n = re.size
        var j = 0
        for (i in 0 until n) {
            if (i < j) {
                val tr = re[i]; re[i] = re[j]; re[j] = tr
                val ti = im[i]; im[i] = im[j]; im[j] = ti
            }
            var m = n shr 1
            while (m >= 1 && j >= m) { j -= m; m = m shr 1 }
            j += m
        }
        var len = 2
        while (len <= n) {
            val ang = -2.0 * PI / len
            val wlr = cos(ang); val wli = sin(ang)
            val half = len shr 1
            var i = 0
            while (i < n) {
                var wr = 1.0; var wi = 0.0
                for (k in 0 until half) {
                    val u = i + k; val v = u + half
                    val tr = re[v] * wr - im[v] * wi
                    val ti = re[v] * wi + im[v] * wr
                    re[v] = re[u] - tr; im[v] = im[u] - ti
                    re[u] += tr; im[u] += ti
                    val nw = wr * wlr - wi * wli
                    wi = wr * wli + wi * wlr; wr = nw
                }
                i += len
            }
            len = len shl 1
        }
    }

    private fun smoothSpec(src: FloatArray): DoubleArray {
        val out = DoubleArray(32)
        for (i in 0 until 32) {
            val f = DspV2Store.CTR32[i]
            val rad = if (f < 350.0) 1 else if (f < 2200.0) 1 else 2
            var s = 0.0; var wSum = 0.0
            for (k in -rad..rad) {
                val idx = (i + k).coerceIn(0, 31)
                val w = (rad + 1 - abs(k)).toDouble()
                s += src[idx] * w; wSum += w
            }
            out[i] = s / wSum
        }
        return out
    }

    private fun targetCurve(f: Double, taste: Int, fSafe: Double): Double {
        // Duong cong goc Harman nghieng nhe (tram +2.5dB, cao giam dan -2.2dB)
        var t = 2.5 / (1.0 + (f / 150.0).pow(2.2)) - 2.2 / (1.0 + (3500.0 / f).pow(1.6))
        when (taste) {
            1 -> { // Vocal / Bolero
                t += -1.5 / (1.0 + (f / 140.0).pow(2.0)) +
                     2.2 / (1.0 + ((ln(f / 1300.0) / ln(2.0)) / 1.1).pow(2.0)) +
                     0.8 / (1.0 + (7500.0 / f).pow(2.0))
            }
            2 -> { // Bass Luc EDM
                if (f >= fSafe * 0.9) t += 3.5 / (1.0 + (f / 120.0).pow(2.2))
                t += -1.0 / (1.0 + ((ln(f / 1000.0) / ln(2.0)) / 0.9).pow(2.0)) +
                     1.6 / (1.0 + (6500.0 / f).pow(2.0))
            }
            3 -> { // Sang chi tiet
                t += -0.6 / (1.0 + (f / 140.0).pow(2.0)) + 2.8 / (1.0 + (3200.0 / f).pow(2.0))
            }
            4 -> { // Diu tai Ban dem
                t += -1.6 / (1.0 + (f / 110.0).pow(2.0)) -
                     2.6 / (1.0 + ((ln(f / 3600.0) / ln(2.0)) / 0.9).pow(2.0)) -
                     1.8 / (1.0 + (8500.0 / f).pow(2.0))
            }
        }
        return t
    }

    fun computeCalibration(c: DspV2Cfg, applySafety: Boolean) {
        if (c.hasMeas == 0) {
            c.calL.fill(0f); c.calR.fill(0f)
            return
        }
        var fSafe = when (c.calSize) { 0 -> 85.0; 1 -> 56.0; else -> 38.0 }
        if (c.calSpk == 0) fSafe = max(fSafe, 78.0)
        if (c.calSpk in 2..4 && c.calSize > 0) fSafe = min(fSafe, 42.0)
        if (c.calBox == 3) fSafe = max(fSafe, 110.0)
        if ((c.calBox == 1 || c.calBox == 2) && c.calFb in 35..120) fSafe = c.calFb.toDouble()

        val maxBoost = when (c.calAmp) { 0 -> 1.8; 2 -> 2.5; else -> 3.5 }
        val maxCut = -9.0
        val subSlope = if (c.calBox == 1 || c.calBox == 2) 24 else 12

        fun calcSide(meas: FloatArray, passLo: Double, passHi: Double): FloatArray {
            val sm = smoothSpec(meas)
            val out = FloatArray(32)
            for (i in 0 until 32) {
                val f = DspV2Store.CTR32[i]
                val tgt = targetCurve(f, c.calTaste, fSafe)
                var wMic = when {
                    f < fSafe -> 0.0
                    f < fSafe * 1.25 -> (f - fSafe) / (fSafe * 0.25)
                    f <= 10500.0 -> 1.0
                    f < 13500.0 -> (13500.0 - f) / 3000.0
                    else -> 0.0
                }
                if (c.calPlay == 2 && c.chMode == 1 && (f < passLo * 0.85 || f > passHi * 1.15)) {
                    wMic = 0.0
                }
                var corr = (tgt - sm[i]) * wMic + tgt * (1.0 - wMic) * 0.45
                // Khong bom duoi fSafe; cat bao ve Subsonic cho thung hoi / cong huong / mini
                if (f < fSafe) {
                    val subFc = if (c.calBox == 2) fSafe * 0.92 else if (c.calBox == 1) fSafe * 0.86 else fSafe * 0.72
                    val subCut = (if (subSlope == 24) -20.0 else -10.0) * log10(1.0 + (subFc / f).pow(4.0))
                    corr = min(0.0, corr) + subCut
                }
                if (c.calSpk == 0 && f in 90.0..145.0 && c.calBox != 3) corr += 0.9 // am nhe cho loa mini
                if (c.calSpk == 3 && f in 160.0..300.0) corr += 0.8 // day giong cho 2.1 mid-treb+sub
                out[i] = corr.coerceIn(maxCut - 15.0, maxBoost).toFloat()
                if (f >= fSafe) out[i] = corr.coerceIn(maxCut, maxBoost).toFloat()
            }
            return out
        }

        c.calL = calcSide(c.measL, c.hpL.toDouble(), c.lpL.toDouble())
        c.calR = calcSide(c.measR, c.hpR.toDouble(), c.lpR.toDouble())

        if (applySafety) {
            c.mbcOn = 1
            c.limOn = 1
            val tasteBass = if (c.calTaste == 2) 12 else 0
            when (c.calAmp) {
                0 -> { c.mbcSub = 60; c.mbcBass = 55; c.mbcMid = 20; c.mbcHigh = 20; c.limThr = -3; c.pre = -2 }
                2 -> { c.mbcSub = 55; c.mbcBass = 45; c.mbcMid = 20; c.mbcHigh = 20; c.limThr = -2; c.pre = -4 }
                else -> {
                    val bSub = when (c.calSpk) { 0 -> 50; 1 -> 30; 2, 3 -> 40; else -> 18 }
                    c.mbcSub = (bSub + tasteBass).coerceAtMost(80)
                    c.mbcBass = (bSub - 5 + tasteBass).coerceAtMost(75)
                    c.mbcMid = 15; c.mbcHigh = 15; c.limThr = -1; c.pre = -1
                }
            }
        }
    }
}
