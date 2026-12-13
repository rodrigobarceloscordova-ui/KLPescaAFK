package com.example.klfishing

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.random.Random

private class Analysis(
    val mCount: Int,
    val tCount: Int,
    val mPos: Float,
    val tPos: Float,
    val active: Boolean
)

private enum class Phase { CAST, WAIT, MINI }

/**
 * Serviço em primeiro plano: captura a tela (MediaProjection), mostra o painel flutuante
 * e roda o ciclo de pesca (lançar -> esperar -> minigame -> concluir -> repetir).
 */
class BotService : Service() {

    private lateinit var cfg: Config
    private lateinit var wm: WindowManager
    private var projection: MediaProjection? = null
    private var reader: ImageReader? = null
    private var vdisplay: VirtualDisplay? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null
    private val main = Handler(Looper.getMainLooper())

    @Volatile private var paused = true
    @Volatile private var count = 0
    @Volatile private var lastPress = false
    @Volatile private var last = Analysis(0, 0, 0f, 0f, false)
    private var started = false

    private var capW = 0
    private var capH = 0
    private var scale = 2f

    private var panel: LinearLayout? = null
    private var tvCount: TextView? = null
    private var tvStatus: TextView? = null
    private var calLayer: View? = null

    override fun onBind(intent: Intent?): IBinder? = null

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun ui(f: () -> Unit) { main.post { f() } }
    private fun setStatus(s: String) { ui { tvStatus?.text = s } }
    private fun toast(s: String) { ui { Toast.makeText(this, s, Toast.LENGTH_LONG).show() } }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (started) return START_NOT_STICKY
        @Suppress("DEPRECATION")
        val data = intent?.getParcelableExtra<Intent>("data")
        val code = intent?.getIntExtra("code", 0) ?: 0
        if (data == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        started = true
        cfg = Config(this)
        wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        startFg()
        startCapture(code, data)
        buildPanel()
        job = scope.launch { engine() }
        return START_NOT_STICKY
    }

    private fun startFg() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel("bot", "KL Pesca AFK", NotificationManager.IMPORTANCE_LOW)
        )
        val n = Notification.Builder(this, "bot")
            .setContentTitle("KL Pesca AFK")
            .setContentText("Painel flutuante ativo")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(1, n)
        }
    }

    @Suppress("DEPRECATION")
    private fun startCapture(code: Int, data: Intent) {
        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val mp = mpm.getMediaProjection(code, data)
        projection = mp
        mp.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() { stopSelf() }
        }, main)

        val m = DisplayMetrics()
        wm.defaultDisplay.getRealMetrics(m)
        // O Roblox roda em paisagem: a captura é sempre em paisagem, em meia resolução.
        val longSide = maxOf(m.widthPixels, m.heightPixels)
        val shortSide = minOf(m.widthPixels, m.heightPixels)
        capW = longSide / 2
        capH = shortSide / 2
        scale = longSide.toFloat() / capW

        val r = ImageReader.newInstance(capW, capH, PixelFormat.RGBA_8888, 2)
        reader = r
        vdisplay = mp.createVirtualDisplay(
            "klfish", capW, capH, m.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, r.surface, null, null
        )
    }

    // ---------------------------------------------------------------- Painel flutuante

    private fun buildPanel() {
        val p = LinearLayout(this)
        p.orientation = LinearLayout.VERTICAL
        p.setBackgroundColor(0xCC101820.toInt())
        p.setPadding(dp(8), dp(6), dp(8), dp(6))

        val c = TextView(this)
        c.setTextColor(Color.WHITE)
        c.textSize = 15f
        c.text = "Pescarias: 0  (arraste aqui)"
        val s = TextView(this)
        s.setTextColor(0xFFB0BEC5.toInt())
        s.textSize = 11f
        s.text = "Pausado"
        tvCount = c
        tvStatus = s

        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        fun btn(label: String, f: () -> Unit) {
            val b = Button(this)
            b.text = label
            b.textSize = 12f
            b.isAllCaps = false
            b.minWidth = 0
            b.minimumWidth = 0
            b.setPadding(dp(8), 0, dp(8), 0)
            b.setOnClickListener { f() }
            row.addView(b, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(38)))
        }
        btn("Iniciar") { startBot() }
        btn("Pausar") { pauseBot() }
        btn("Parar") { stopSelf() }
        btn("Calibrar") { calibrate() }

        p.addView(c)
        p.addView(s)
        p.addView(row)

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
            PixelFormat.TRANSLUCENT
        )
        lp.gravity = Gravity.TOP or Gravity.START
        lp.x = dp(4)
        lp.y = dp(120)

        var sx = 0
        var sy = 0
        var dx = 0f
        var dy = 0f
        c.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> { sx = lp.x; sy = lp.y; dx = e.rawX; dy = e.rawY }
                MotionEvent.ACTION_MOVE -> {
                    lp.x = sx + (e.rawX - dx).toInt()
                    lp.y = sy + (e.rawY - dy).toInt()
                    wm.updateViewLayout(p, lp)
                }
            }
            true
        }
        panel = p
        wm.addView(p, lp)
    }

    private fun startBot() {
        if (!cfg.calibrated()) {
            toast("Calibre primeiro (botão Calibrar)")
            return
        }
        if (AutoFishService.instance == null) {
            toast("Acessibilidade desativada")
            return
        }
        paused = false
    }

    private fun pauseBot() {
        paused = true
        setStatus("Pausado")
    }

    // ---------------------------------------------------------------- Calibração

    private fun calibrate() {
        pauseBot()
        if (calLayer != null) return
        val steps = listOf(
            "1/5: toque no ponto de PESCAR (onde lança e segura)",
            "2/5: toque no canto SUPERIOR ESQUERDO da área do minigame",
            "3/5: toque no canto INFERIOR DIREITO da área do minigame",
            "4/5: com o minigame na tela, toque no objeto CONTROLADO",
            "5/5: com o minigame na tela, toque no ALVO"
        )
        var step = 0
        var cornerX = 0
        var cornerY = 0

        val layer = FrameLayout(this)
        layer.setBackgroundColor(0x01000000)
        val bar = LinearLayout(this)
        bar.orientation = LinearLayout.HORIZONTAL
        bar.setBackgroundColor(0xEE000000.toInt())
        bar.setPadding(dp(8), dp(4), dp(8), dp(4))
        val tv = TextView(this)
        tv.setTextColor(Color.YELLOW)
        tv.textSize = 13f
        tv.text = steps[0]
        bar.addView(tv, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        fun finish(msg: String) {
            calLayer?.let { runCatching { wm.removeView(it) } }
            calLayer = null
            toast(msg)
        }
        fun next() {
            step++
            if (step >= steps.size) finish("Calibração concluída") else tv.text = steps[step]
        }

        val skip = Button(this)
        skip.text = "Pular"
        skip.isAllCaps = false
        skip.setOnClickListener { next() }
        val cancel = Button(this)
        cancel.text = "Sair"
        cancel.isAllCaps = false
        cancel.setOnClickListener { finish("Calibração encerrada") }
        bar.addView(skip)
        bar.addView(cancel)
        layer.addView(
            bar,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP)
        )

        layer.setOnTouchListener { _, e ->
            if (e.action == MotionEvent.ACTION_UP) {
                val x = e.rawX.toInt()
                val y = e.rawY.toInt()
                when (step) {
                    0 -> { cfg.actionX = x; cfg.actionY = y; next() }
                    1 -> { cornerX = x; cornerY = y; next() }
                    2 -> {
                        cfg.regionL = minOf(cornerX, x)
                        cfg.regionR = maxOf(cornerX, x)
                        cfg.regionT = minOf(cornerY, y)
                        cfg.regionB = maxOf(cornerY, y)
                        next()
                    }
                    else -> {
                        val isController = step == 3
                        scope.launch {
                            var col: Int? = null
                            var tries = 0
                            while (col == null && tries < 30) {
                                col = sampleColor(x, y)
                                if (col == null) delay(60)
                                tries++
                            }
                            ui {
                                if (col == null) {
                                    toast("Não consegui ler a cor. Tente de novo.")
                                } else {
                                    if (isController) cfg.controlledColor = col else cfg.targetColor = col
                                    next()
                                }
                            }
                        }
                    }
                }
            }
            true
        }

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        )
        lp.gravity = Gravity.TOP or Gravity.START
        calLayer = layer
        wm.addView(layer, lp)
    }

    // ---------------------------------------------------------------- Visão

    private fun sampleColor(sx: Int, sy: Int): Int? {
        val img = try { reader?.acquireLatestImage() } catch (e: Exception) { null } ?: return null
        try {
            val pl = img.planes[0]
            val x = (sx / scale).toInt().coerceIn(0, capW - 1)
            val y = (sy / scale).toInt().coerceIn(0, capH - 1)
            val o = y * pl.rowStride + x * pl.pixelStride
            val b = pl.buffer
            val r = b.get(o).toInt() and 0xFF
            val g = b.get(o + 1).toInt() and 0xFF
            val bl = b.get(o + 2).toInt() and 0xFF
            return (0xFF shl 24) or (r shl 16) or (g shl 8) or bl
        } finally {
            img.close()
        }
    }

    /** Procura as duas cores dentro da área calibrada e calcula a posição média de cada uma. */
    private fun analyze(): Analysis {
        val img = try { reader?.acquireLatestImage() } catch (e: Exception) { null } ?: return last
        try {
            val pl = img.planes[0]
            val buf = pl.buffer
            val rs = pl.rowStride
            val ps = pl.pixelStride
            val l = (cfg.regionL / scale).toInt().coerceIn(0, capW - 1)
            val r = (cfg.regionR / scale).toInt().coerceIn(0, capW - 1)
            val t = (cfg.regionT / scale).toInt().coerceIn(0, capH - 1)
            val bt = (cfg.regionB / scale).toInt().coerceIn(0, capH - 1)
            val mc = if (cfg.swapRoles == 0) cfg.controlledColor else cfg.targetColor
            val tc = if (cfg.swapRoles == 0) cfg.targetColor else cfg.controlledColor
            val mr = (mc shr 16) and 0xFF; val mg = (mc shr 8) and 0xFF; val mb = mc and 0xFF
            val tr = (tc shr 16) and 0xFF; val tg = (tc shr 8) and 0xFF; val tb = tc and 0xFF
            val tol = cfg.colorTol
            val vertical = cfg.vertical == 1
            var mN = 0
            var tN = 0
            var mS = 0L
            var tS = 0L
            val limit = buf.limit()
            var y = t
            while (y <= bt) {
                var x = l
                while (x <= r) {
                    val o = y * rs + x * ps
                    if (o + 2 < limit) {
                        val pr = buf.get(o).toInt() and 0xFF
                        val pg = buf.get(o + 1).toInt() and 0xFF
                        val pb = buf.get(o + 2).toInt() and 0xFF
                        if (abs(pr - mr) <= tol && abs(pg - mg) <= tol && abs(pb - mb) <= tol) {
                            mN++
                            mS += if (vertical) y else x
                        } else if (abs(pr - tr) <= tol && abs(pg - tg) <= tol && abs(pb - tb) <= tol) {
                            tN++
                            tS += if (vertical) y else x
                        }
                    }
                    x += 2
                }
                y += 2
            }
            val res = Analysis(
                mN, tN,
                if (mN > 0) mS.toFloat() / mN else 0f,
                if (tN > 0) tS.toFloat() / tN else 0f,
                mN >= cfg.minPixels && tN >= cfg.minPixels
            )
            last = res
            return res
        } finally {
            img.close()
        }
    }

    // ---------------------------------------------------------------- Ciclo de pesca

    private fun jitter(v: Int): Long {
        val j = v * cfg.jitterPct / 100
        return (v + Random.nextInt(-j, j + 1)).coerceAtLeast(1).toLong()
    }

    private suspend fun engine() {
        var phase = Phase.CAST
        var phaseStart = 0L
        var lastSeen = 0L
        var hits = 0
        while (currentCoroutineContext().isActive) {
            if (paused) {
                phase = Phase.CAST
                hits = 0
                delay(150)
                continue
            }
            val svc = AutoFishService.instance
            if (svc == null) {
                setStatus("Acessibilidade desativada")
                delay(500)
                continue
            }
            when (phase) {
                Phase.CAST -> {
                    setStatus("Lançando a linha")
                    svc.press(cfg.actionX, cfg.actionY, jitter(cfg.castHoldMs))
                    delay(jitter(cfg.afterCastMs))
                    hits = 0
                    phase = Phase.WAIT
                    phaseStart = System.currentTimeMillis()
                }
                Phase.WAIT -> {
                    val a = analyze()
                    setStatus("Esperando mordida (M=${a.mCount} A=${a.tCount})")
                    if (a.active) hits++ else hits = 0
                    if (hits >= 2) {
                        phase = Phase.MINI
                        phaseStart = System.currentTimeMillis()
                        lastSeen = phaseStart
                    } else if (System.currentTimeMillis() - phaseStart > cfg.biteTimeoutSec * 1000L) {
                        setStatus("Sem mordida, lançando de novo")
                        phase = Phase.CAST
                    }
                    delay(cfg.scanMs.toLong())
                }
                Phase.MINI -> {
                    val a = analyze()
                    val now = System.currentTimeMillis()
                    if (a.active) {
                        lastSeen = now
                        control(svc, a)
                    } else {
                        setStatus("Minigame sumiu... confirmando fim")
                        if (now - lastSeen > cfg.endGraceMs) {
                            count++
                            val c = count
                            ui { tvCount?.text = "Pescarias: $c" }
                            setStatus("Pescaria concluída")
                            delay(jitter(cfg.betweenMs))
                            phase = Phase.CAST
                            continue
                        }
                        delay(cfg.scanMs.toLong())
                    }
                    if (now - phaseStart > cfg.miniTimeoutSec * 1000L) {
                        setStatus("Minigame demorou demais, reiniciando")
                        phase = Phase.CAST
                    }
                }
            }
        }
    }

    /** Liga/desliga o toque (em pulsos) para aproximar o objeto controlado do alvo. */
    private suspend fun control(svc: AutoFishService, a: Analysis) {
        val err = a.tPos - a.mPos
        val press = when {
            abs(err) < 2f -> lastPress
            cfg.holdTowardLow == 1 -> err < 0
            else -> err > 0
        }
        lastPress = press
        setStatus("Minigame: obj=${a.mPos.toInt()} alvo=${a.tPos.toInt()} " + if (press) "SEGURA" else "solta")
        if (press) {
            svc.press(cfg.actionX, cfg.actionY, cfg.pulseMs.toLong())
        } else {
            delay(cfg.pulseMs.toLong())
        }
    }

    override fun onDestroy() {
        job?.cancel()
        scope.cancel()
        if (::wm.isInitialized) {
            calLayer?.let { runCatching { wm.removeView(it) } }
            panel?.let { runCatching { wm.removeView(it) } }
        }
        runCatching { vdisplay?.release() }
        runCatching { reader?.close() }
        runCatching { projection?.stop() }
        super.onDestroy()
    }
}