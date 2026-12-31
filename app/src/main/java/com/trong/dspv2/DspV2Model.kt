package com.trong.dspv2

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.*

data class PeqFilter(val type: Int, val fc: Double, val gain: Double, val q: Double) // 0:PK 1:LS 2:HS

class DspV2Cfg(
    var bypass: Int = 0,
    var attachMode: Int = 0, // 0: Toan he thong | 1: Theo tung app
    var bx: Int = 0,         // -100 Am .. +100 Sang
    var by: Int = 0,         // -100 Diu .. +100 Soi dong
    var activeVol: Int = 1,  // Bose Active Volume
    var activeStr: Int = 65, // Do manh Active Volume 0..100
    var punch: Int = 25,     // Luc Bass 0..100
    var vocal: Int = 1,      // Ngot giong 0/1
    var pre: Int = 0,        // -15..+6 dB
    var eq: IntArray = IntArray(15), // -24..+24 (buoc 0.5dB)
    var autoEqOn: Int = 0,
    var autoEqText: String = "",
    // Phan kenh L / R tu do
    var chMode: Int = 0,     // 0: Stereo | 1: 2-Way tu do
    var roleL: Int = 1,      // 0:Full 1:Sub/Bass 2:Mid-Bass 3:Mid-Treb 4:Treb 5:Tat
    var roleR: Int = 3,
    var hpL: Int = 38, var lpL: Int = 150,
    var hpR: Int = 150, var lpR: Int = 18000,
    var slpL: Int = 24, var slpR: Int = 24,
    var gainL: Int = 0, var gainR: Int = 0,
    var muteL: Int = 0, var muteR: Int = 0,
    var bal: Int = 0,        // -10..+10
    // Dynamics 4-Band MBC & Limiter
    var mbcOn: Int = 1,
    var mbcSub: Int = 35, var mbcBass: Int = 30, var mbcMid: Int = 15, var mbcHigh: Int = 15,
    var limOn: Int = 1, var limThr: Int = -1, var limRel: Int = 60,
    // Auto-Profile theo thiet bi Bluetooth
    var autoProf: Int = 1
) {
    fun copy(): DspV2Cfg = DspV2Cfg(
        bypass, attachMode, bx, by, activeVol, activeStr, punch, vocal, pre, eq.copyOf(),
        autoEqOn, autoEqText, chMode, roleL, roleR, hpL, lpL, hpR, lpR, slpL, slpR,
        gainL, gainR, muteL, muteR, bal, mbcOn, mbcSub, mbcBass, mbcMid, mbcHigh,
        limOn, limThr, limRel, autoProf
    )
}

object DspV2Store {
    val EQ15 = doubleArrayOf(
        31.0, 50.0, 80.0, 125.0, 200.0, 315.0, 500.0, 800.0,
        1250.0, 2000.0, 3150.0, 5000.0, 8000.0, 12500.0, 16000.0
    )
    // 32 tan so cat tren cho DynamicsProcessing (tang dan nghiem ngat)
    val CUT32 = floatArrayOf(
        28f, 35f, 44f, 55f, 69f, 86f, 108f, 135f,
        170f, 212f, 266f, 333f, 417f, 522f, 654f, 819f,
        1025f, 1284f, 1608f, 2013f, 2521f, 3157f, 3953f, 4950f,
        6199f, 7762f, 9720f, 12171f, 15241f, 17500f, 19000f, 20000f
    )
    val CTR32 = DoubleArray(32) { i ->
        val lo = if (i == 0) 20.0 else CUT32[i - 1].toDouble()
        sqrt(lo * CUT32[i].toDouble())
    }
    val MBC4 = floatArrayOf(90f, 300f, 3500f, 20000f)

    private val lock = Any()
    var cfg = defPreset(0)
    @Volatile var curP = 0
    @Volatile var volPct = 50
    @Volatile var devKey = "BUILTIN"
    @Volatile var devName = "Loa điện thoại"
    @Volatile var dspStatus = "Đang khởi động..."
    @Volatile var testMode = 0   // 0:Tat 1:Sin 2:Pink 3:Sweep
    @Volatile var testFreq = 200
    @Volatile var testCh = 0     // 0:Ca 2 1:Chi L 2:Chi R
    @Volatile var onChanged: (() -> Unit)? = null

    private var parsedPeq = emptyList<PeqFilter>()
    private var parsedGraph = emptyList<Pair<Double, Double>>()
    private val devMap = LinkedHashMap<String, Int>()
    private val devLabels = LinkedHashMap<String, String>()

    fun defPreset(idx: Int): DspV2Cfg = when (idx) {
        0 -> DspV2Cfg(bx = -10, by = 15, activeVol = 1, activeStr = 65, punch = 25, vocal = 1, chMode = 0)
        1 -> DspV2Cfg(bx = 15, by = 10, activeVol = 1, activeStr = 55, punch = 15, vocal = 1, chMode = 0)
        2 -> DspV2Cfg(bx = -25, by = 45, activeVol = 1, activeStr = 80, punch = 55, vocal = 0, mbcSub = 55, mbcBass = 45, chMode = 0)
        3 -> DspV2Cfg(bx = -15, by = 15, activeVol = 1, activeStr = 60, punch = 35, vocal = 1, chMode = 1, roleL = 1, hpL = 40, lpL = 150, roleR = 3, hpR = 150, lpR = 18000, gainR = -1)
        4 -> DspV2Cfg(bx = 5, by = 10, activeVol = 1, activeStr = 50, punch = 20, vocal = 1, chMode = 1, roleL = 2, hpL = 45, lpL = 2500, roleR = 4, hpR = 2500, lpR = 18000, gainR = -2)
        else -> DspV2Cfg(bx = 0, by = 0, activeVol = 0, punch = 0, vocal = 0, mbcOn = 0, chMode = 0)
    }

    fun init(ctx: Context) {
        val sp = ctx.getSharedPreferences("trong_dsp_v2", Context.MODE_PRIVATE)
        loadDevMap(sp.getString("devmap", "{}") ?: "{}")
        loadPreset(ctx, sp.getInt("lp", 0), notify = false)
    }

    private fun loadDevMap(raw: String) {
        devMap.clear(); devLabels.clear()
        try {
            val o = JSONObject(raw)
            val it = o.keys()
            while (it.hasNext()) {
                val k = it.next()
                val v = o.optJSONObject(k)
                if (v != null) {
                    devMap[k] = v.optInt("p", 0).coerceIn(0, 5)
                    devLabels[k] = v.optString("n", k)
                }
            }
        } catch (_: Exception) {}
    }

    private fun saveDevMap(ctx: Context) {
        val o = JSONObject()
        for ((k, p) in devMap) {
            o.put(k, JSONObject().put("p", p).put("n", devLabels[k] ?: k))
        }
        ctx.getSharedPreferences("trong_dsp_v2", Context.MODE_PRIVATE)
            .edit().putString("devmap", o.toString()).apply()
    }

    fun bindCurrentDevice(ctx: Context, presetIdx: Int) {
        val p = presetIdx.coerceIn(0, 5)
        devMap[devKey] = p
        devLabels[devKey] = devName
        saveDevMap(ctx)
        savePreset(ctx, p)
    }

    fun unbindDevice(ctx: Context, key: String) {
        devMap.remove(key); devLabels.remove(key)
        saveDevMap(ctx)
    }

    fun onDeviceChanged(ctx: Context, key: String, name: String) {
        devKey = key; devName = name
        val auto = synchronized(lock) { cfg.autoProf == 1 }
        if (auto && devMap.containsKey(key)) {
            val p = devMap[key] ?: 0
            if (p != curP) loadPreset(ctx, p, notify = true)
        }
    }

    fun savePreset(ctx: Context, idx: Int) {
        val p = idx.coerceIn(0, 5); curP = p
        val c = synchronized(lock) { cfg.copy() }
        val o = JSONObject().apply {
            put("bypass", c.bypass); put("attachMode", c.attachMode)
            put("bx", c.bx); put("by", c.by); put("activeVol", c.activeVol); put("activeStr", c.activeStr)
            put("punch", c.punch); put("vocal", c.vocal); put("pre", c.pre)
            val eqA = JSONArray(); c.eq.forEach { eqA.put(it) }; put("eq", eqA)
            put("autoEqOn", c.autoEqOn); put("autoEqText", c.autoEqText)
            put("chMode", c.chMode); put("roleL", c.roleL); put("roleR", c.roleR)
            put("hpL", c.hpL); put("lpL", c.lpL); put("hpR", c.hpR); put("lpR", c.lpR)
            put("slpL", c.slpL); put("slpR", c.slpR); put("gainL", c.gainL); put("gainR", c.gainR)
            put("muteL", c.muteL); put("muteR", c.muteR); put("bal", c.bal)
            put("mbcOn", c.mbcOn); put("mbcSub", c.mbcSub); put("mbcBass", c.mbcBass)
            put("mbcMid", c.mbcMid); put("mbcHigh", c.mbcHigh)
            put("limOn", c.limOn); put("limThr", c.limThr); put("limRel", c.limRel)
            put("autoProf", c.autoProf)
        }
        ctx.getSharedPreferences("trong_dsp_v2", Context.MODE_PRIVATE).edit()
            .putString("p$p", o.toString()).putInt("lp", p).apply()
    }

    fun loadPreset(ctx: Context, idx: Int, notify: Boolean = true) {
        val p = idx.coerceIn(0, 5); curP = p
        val raw = ctx.getSharedPreferences("trong_dsp_v2", Context.MODE_PRIVATE).getString("p$p", null)
        val c = defPreset(p)
        if (raw != null) {
            try {
                val o = JSONObject(raw)
                c.bypass = o.optInt("bypass", c.bypass)
                c.attachMode = o.optInt("attachMode", c.attachMode)
                c.bx = o.optInt("bx", c.bx); c.by = o.optInt("by", c.by)
                c.activeVol = o.optInt("activeVol", c.activeVol); c.activeStr = o.optInt("activeStr", c.activeStr)
                c.punch = o.optInt("punch", c.punch); c.vocal = o.optInt("vocal", c.vocal)
                c.pre = o.optInt("pre", c.pre)
                val eqA = o.optJSONArray("eq")
                if (eqA != null) for (i in 0 until min(15, eqA.length())) c.eq[i] = eqA.optInt(i, 0)
                c.autoEqOn = o.optInt("autoEqOn", c.autoEqOn)
                c.autoEqText = o.optString("autoEqText", "")
                c.chMode = o.optInt("chMode", c.chMode)
                c.roleL = o.optInt("roleL", c.roleL); c.roleR = o.optInt("roleR", c.roleR)
                c.hpL = o.optInt("hpL", c.hpL); c.lpL = o.optInt("lpL", c.lpL)
                c.hpR = o.optInt("hpR", c.hpR); c.lpR = o.optInt("lpR", c.lpR)
                c.slpL = o.optInt("slpL", c.slpL); c.slpR = o.optInt("slpR", c.slpR)
                c.gainL = o.optInt("gainL", c.gainL); c.gainR = o.optInt("gainR", c.gainR)
                c.muteL = o.optInt("muteL", c.muteL); c.muteR = o.optInt("muteR", c.muteR)
                c.bal = o.optInt("bal", c.bal)
                c.mbcOn = o.optInt("mbcOn", c.mbcOn)
                c.mbcSub = o.optInt("mbcSub", c.mbcSub); c.mbcBass = o.optInt("mbcBass", c.mbcBass)
                c.mbcMid = o.optInt("mbcMid", c.mbcMid); c.mbcHigh = o.optInt("mbcHigh", c.mbcHigh)
                c.limOn = o.optInt("limOn", c.limOn); c.limThr = o.optInt("limThr", c.limThr)
                c.limRel = o.optInt("limRel", c.limRel); c.autoProf = o.optInt("autoProf", c.autoProf)
            } catch (_: Exception) {}
        }
        synchronized(lock) {
            cfg = c
            parseAutoEq(c.autoEqText)
        }
        if (notify) onChanged?.invoke()
    }

    fun swapLR() {
        synchronized(lock) {
            val tR = cfg.roleL; cfg.roleL = cfg.roleR; cfg.roleR = tR
            val tH = cfg.hpL; cfg.hpL = cfg.hpR; cfg.hpR = tH
            val tL = cfg.lpL; cfg.lpL = cfg.lpR; cfg.lpR = tL
            val tS = cfg.slpL; cfg.slpL = cfg.slpR; cfg.slpR = tS
            val tG = cfg.gainL; cfg.gainL = cfg.gainR; cfg.gainR = tG
            val tM = cfg.muteL; cfg.muteL = cfg.muteR; cfg.muteR = tM
        }
        onChanged?.invoke()
    }

    fun setParam(k: String, v: String) {
        if (k == "testMode") { testMode = (v.toIntOrNull() ?: 0).coerceIn(0, 3); onChanged?.invoke(); return }
        if (k == "testFreq") { testFreq = (v.toIntOrNull() ?: 200).coerceIn(25, 16000); onChanged?.invoke(); return }
        if (k == "testCh") { testCh = (v.toIntOrNull() ?: 0).coerceIn(0, 2); onChanged?.invoke(); return }
        synchronized(lock) {
            if (k == "autoEqText") {
                cfg.autoEqText = v
                parseAutoEq(v)
            } else {
                val iv = v.toIntOrNull() ?: 0
                when {
                    k == "bypass" -> cfg.bypass = if (iv != 0) 1 else 0
                    k == "attachMode" -> cfg.attachMode = if (iv != 0) 1 else 0
                    k == "bx" -> cfg.bx = iv.coerceIn(-100, 100)
                    k == "by" -> cfg.by = iv.coerceIn(-100, 100)
                    k == "activeVol" -> cfg.activeVol = if (iv != 0) 1 else 0
                    k == "activeStr" -> cfg.activeStr = iv.coerceIn(0, 100)
                    k == "punch" -> cfg.punch = iv.coerceIn(0, 100)
                    k == "vocal" -> cfg.vocal = if (iv != 0) 1 else 0
                    k == "pre" -> cfg.pre = iv.coerceIn(-15, 6)
                    k == "autoEqOn" -> cfg.autoEqOn = if (iv != 0) 1 else 0
                    k == "chMode" -> cfg.chMode = if (iv != 0) 1 else 0
                    k == "roleL" -> cfg.roleL = iv.coerceIn(0, 5)
                    k == "roleR" -> cfg.roleR = iv.coerceIn(0, 5)
                    k == "hpL" -> cfg.hpL = iv.coerceIn(20, 16000)
                    k == "lpL" -> cfg.lpL = iv.coerceIn(40, 18000)
                    k == "hpR" -> cfg.hpR = iv.coerceIn(20, 16000)
                    k == "lpR" -> cfg.lpR = iv.coerceIn(40, 18000)
                    k == "slpL" -> cfg.slpL = if (iv == 12) 12 else 24
                    k == "slpR" -> cfg.slpR = if (iv == 12) 12 else 24
                    k == "gainL" -> cfg.gainL = iv.coerceIn(-12, 6)
                    k == "gainR" -> cfg.gainR = iv.coerceIn(-12, 6)
                    k == "muteL" -> cfg.muteL = if (iv != 0) 1 else 0
                    k == "muteR" -> cfg.muteR = if (iv != 0) 1 else 0
                    k == "bal" -> cfg.bal = iv.coerceIn(-10, 10)
                    k == "mbcOn" -> cfg.mbcOn = if (iv != 0) 1 else 0
                    k == "mbcSub" -> cfg.mbcSub = iv.coerceIn(0, 100)
                    k == "mbcBass" -> cfg.mbcBass = iv.coerceIn(0, 100)
                    k == "mbcMid" -> cfg.mbcMid = iv.coerceIn(0, 100)
                    k == "mbcHigh" -> cfg.mbcHigh = iv.coerceIn(0, 100)
                    k == "limOn" -> cfg.limOn = if (iv != 0) 1 else 0
                    k == "limThr" -> cfg.limThr = iv.coerceIn(-12, 0)
                    k == "limRel" -> cfg.limRel = iv.coerceIn(10, 300)
                    k == "autoProf" -> cfg.autoProf = if (iv != 0) 1 else 0
                    k == "eqall" -> v.split(",").forEachIndexed { i, s ->
                        if (i < 15) cfg.eq[i] = (s.toIntOrNull() ?: 0).coerceIn(-24, 24)
                    }
                    k.startsWith("eq") -> {
                        val idx = k.substring(2).toIntOrNull() ?: -1
                        if (idx in 0..14) cfg.eq[idx] = iv.coerceIn(-24, 24)
                    }
                }
            }
        }
        onChanged?.invoke()
    }

    private fun parseAutoEq(text: String) {
        val peqs = ArrayList<PeqFilter>()
        val pts = ArrayList<Pair<Double, Double>>()
        val rePeq = Regex("""(?i)(PK|LSC|LS|HSC|HS)\s+Fc\s+([\d.]+)\s*Hz\s+Gain\s+([-+]?[\d.]+)\s*dB\s+Q\s+([\d.]+)""")
        for (line in text.lines()) {
            val trim = line.trim()
            if (trim.startsWith("GraphicEQ:", ignoreCase = true)) {
                val body = trim.substringAfter(":")
                for (tok in body.split(";")) {
                    val parts = tok.trim().split(Regex("""\s+"""))
                    if (parts.size >= 2) {
                        val f = parts[0].toDoubleOrNull(); val g = parts[1].toDoubleOrNull()
                        if (f != null && g != null) pts.add(f to g)
                    }
                }
            } else {
                val m = rePeq.find(trim)
                if (m != null) {
                    val tp = when (m.groupValues[1].uppercase()) {
                        "LS", "LSC" -> 1
                        "HS", "HSC" -> 2
                        else -> 0
                    }
                    val fc = m.groupValues[2].toDoubleOrNull() ?: continue
                    val g = m.groupValues[3].toDoubleOrNull() ?: continue
                    val q = m.groupValues[4].toDoubleOrNull() ?: 1.41
                    peqs.add(PeqFilter(tp, fc, g, q.coerceIn(0.2, 18.0)))
                }
            }
        }
        parsedPeq = peqs
        parsedGraph = pts.sortedBy { it.first }
    }

    private fun peakDb(f: Double, fc: Double, g: Double, q: Double): Double {
        if (abs(g) < 0.05) return 0.0
        val u = ln(f / fc) / ln(2.0) // octaves
        val bw = 1.0 / (q.coerceAtLeast(0.25))
        return g / (1.0 + (u / (bw * 0.72)).pow(2.0))
    }

    private fun lowShelfDb(f: Double, fc: Double, g: Double): Double {
        if (abs(g) < 0.05) return 0.0
        val r = (f / fc).pow(2.2)
        return g / (1.0 + r)
    }

    private fun highShelfDb(f: Double, fc: Double, g: Double): Double {
        if (abs(g) < 0.05) return 0.0
        val r = (fc / f).pow(2.2)
        return g / (1.0 + r)
    }

    private fun hpfDb(f: Double, fc: Double, slope: Int): Double {
        if (fc <= 20.0) return 0.0
        val r = (fc / f).pow(4.0)
        return (if (slope == 24) -20.0 else -10.0) * log10(1.0 + r)
    }

    private fun lpfDb(f: Double, fc: Double, slope: Int): Double {
        if (fc >= 18000.0) return 0.0
        val r = (f / fc).pow(4.0)
        return (if (slope == 24) -20.0 else -10.0) * log10(1.0 + r)
    }

    private fun autoEqDb(f: Double): Double {
        var sum = 0.0
        for (p in parsedPeq) {
            sum += when (p.type) {
                1 -> lowShelfDb(f, p.fc, p.gain)
                2 -> highShelfDb(f, p.fc, p.gain)
                else -> peakDb(f, p.fc, p.gain, p.q)
            }
        }
        if (parsedGraph.size >= 2) {
            val pts = parsedGraph
            sum += when {
                f <= pts.first().first -> pts.first().second
                f >= pts.last().first -> pts.last().second
                else -> {
                    var res = 0.0
                    for (i in 0 until pts.size - 1) {
                        if (f >= pts[i].first && f <= pts[i + 1].first) {
                            val t = (ln(f) - ln(pts[i].first)) / (ln(pts[i + 1].first) - ln(pts[i].first))
                            res = pts[i].second + (pts[i + 1].second - pts[i].second) * t
                            break
                        }
                    }
                    res
                }
            }
        }
        return sum
    }

    fun getSnapshot(): DspV2Cfg = synchronized(lock) { cfg.copy() }

    fun calcPreEq32(c: DspV2Cfg, curVolPct: Int): FloatArray {
        val out = FloatArray(32)
        val tx = c.bx / 100.0; val ty = c.by / 100.0
        val vNorm = curVolPct / 100.0
        val aStr = c.activeStr / 100.0
        // Bose Active Volume: nho -> tang tram + leng keng; rat to -> rut bot sub chong re
        val lowBoost = if (c.activeVol == 1 && vNorm < 0.70) ((0.70 - vNorm) / 0.70).pow(1.4) * 7.5 * aStr else 0.0
        val hiBoost  = if (c.activeVol == 1 && vNorm < 0.70) ((0.70 - vNorm) / 0.70).pow(1.4) * 4.0 * aStr else 0.0
        val hiVolCut = if (c.activeVol == 1 && vNorm > 0.80) -((vNorm - 0.80) / 0.20) * 3.5 * aStr else 0.0
        val punchDb = (c.punch / 100.0) * 5.5

        for (i in 0 until 32) {
            val f = CTR32[i]
            var g = 0.0
            for (b in 0 until 15) if (c.eq[b] != 0) g += peakDb(f, EQ15[b], c.eq[b] * 0.5, 2.2)
            if (c.bx != 0 || c.by != 0) {
                g += lowShelfDb(f, 220.0, -4.5 * tx + 4.5 * ty)
                g += peakDb(f, 1100.0, -3.0 * ty, 0.9)
                g += highShelfDb(f, 3800.0, 4.5 * tx + 4.0 * ty)
            }
            if (c.activeVol == 1) {
                g += lowShelfDb(f, 85.0, lowBoost)
                g += highShelfDb(f, 9500.0, hiBoost)
                if (hiVolCut < -0.05) g += lowShelfDb(f, 65.0, hiVolCut)
            }
            if (punchDb > 0.05) g += peakDb(f, 72.0, punchDb, 1.1)
            if (c.vocal == 1) {
                g += peakDb(f, 3200.0, -2.2, 1.6)
                g += peakDb(f, 240.0, 1.4, 1.2)
            }
            if (c.autoEqOn == 1) g += autoEqDb(f)
            out[i] = g.toFloat().coerceIn(-24f, 18f)
        }
        return out
    }

    fun calcPostEq32(c: DspV2Cfg, ch: Int): Pair<FloatArray, Boolean> {
        val out = FloatArray(32)
        val balDb = if (ch == 0 && c.bal > 0) -c.bal * 1.5 else if (ch == 1 && c.bal < 0) c.bal * 1.5 else 0.0
        if (c.chMode == 0) {
            val muted = (ch == 0 && c.muteL == 1) || (ch == 1 && c.muteR == 1)
            for (i in 0 until 32) out[i] = if (muted) -48f else balDb.toFloat().coerceIn(-24f, 6f)
            return out to muted
        }
        val role = if (ch == 0) c.roleL else c.roleR
        val hp = (if (ch == 0) c.hpL else c.hpR).toDouble()
        val lp = (if (ch == 0) c.lpL else c.lpR).toDouble()
        val slp = if (ch == 0) c.slpL else c.slpR
        val gCh = (if (ch == 0) c.gainL else c.gainR).toDouble()
        val muted = (role == 5) || (ch == 0 && c.muteL == 1) || (ch == 1 && c.muteR == 1)
        if (muted) {
            for (i in 0 until 32) out[i] = -48f
            return out to true
        }
        for (i in 0 until 32) {
            val f = CTR32[i]
            var g = gCh + balDb
        
