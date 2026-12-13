package com.example.klfishing

import android.app.Activity
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {

    private class Field(val label: String, val get: () -> Int, val set: (Int) -> Unit)

    private lateinit var cfg: Config
    private lateinit var tvState: TextView
    private lateinit var cbVertical: CheckBox
    private lateinit var cbToLow: CheckBox
    private lateinit var cbSwap: CheckBox
    private val inputs = ArrayList<Pair<Field, EditText>>()

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun label(s: String, size: Float) = TextView(this).apply {
        text = s
        textSize = size
        setPadding(0, dp(8), 0, dp(4))
    }

    private fun button(s: String, f: () -> Unit) = Button(this).apply {
        text = s
        isAllCaps = false
        setOnClickListener { f() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        cfg = Config(this)

        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setPadding(dp(16), dp(16), dp(16), dp(16))
        val scroll = ScrollView(this)
        scroll.addView(root)
        setContentView(scroll)

        root.addView(label("KL Pesca AFK", 24f))
        tvState = label("", 14f)
        root.addView(tvState)

        root.addView(button("1. Permitir sobreposição de tela") {
            startActivity(
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
            )
        })
        root.addView(button("2. Ativar Acessibilidade (KL Pesca AFK)") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        })
        root.addView(button("3. Iniciar painel flutuante") { start() })

        root.addView(label("Intervalos e ajustes", 18f))
        val defs = listOf(
            Field("Segurar ao lançar (ms)", { cfg.castHoldMs }, { cfg.castHoldMs = it }),
            Field("Espera após lançar (ms)", { cfg.afterCastMs }, { cfg.afterCastMs = it }),
            Field("Intervalo de leitura da tela (ms)", { cfg.scanMs }, { cfg.scanMs = it }),
            Field("Duração do pulso no minigame (ms)", { cfg.pulseMs }, { cfg.pulseMs = it }),
            Field("Fim da pescaria: tempo sem minigame (ms)", { cfg.endGraceMs }, { cfg.endGraceMs = it }),
            Field("Pausa entre pescarias (ms)", { cfg.betweenMs }, { cfg.betweenMs = it }),
            Field("Variação aleatória dos tempos (%)", { cfg.jitterPct }, { cfg.jitterPct = it }),
            Field("Máx. esperando mordida (s)", { cfg.biteTimeoutSec }, { cfg.biteTimeoutSec = it }),
            Field("Máx. duração do minigame (s)", { cfg.miniTimeoutSec }, { cfg.miniTimeoutSec = it }),
            Field("Tolerância de cor (0-255)", { cfg.colorTol }, { cfg.colorTol = it }),
            Field("Mín. de pixels para detectar", { cfg.minPixels }, { cfg.minPixels = it })
        )
        for (f in defs) {
            root.addView(label(f.label, 13f))
            val et = EditText(this)
            et.inputType = InputType.TYPE_CLASS_NUMBER
            et.setText(f.get().toString())
            root.addView(et)
            inputs.add(Pair(f, et))
        }

        cbVertical = CheckBox(this)
        cbVertical.text = "Barra do minigame é VERTICAL (desmarque se for horizontal)"
        cbVertical.isChecked = cfg.vertical == 1
        root.addView(cbVertical)

        cbToLow = CheckBox(this)
        cbToLow.text = "Segurar move o objeto para CIMA/ESQUERDA (desmarque se for baixo/direita)"
        cbToLow.isChecked = cfg.holdTowardLow == 1
        root.addView(cbToLow)

        cbSwap = CheckBox(this)
        cbSwap.text = "Inverter papéis das cores (objeto controlado x alvo)"
        cbSwap.isChecked = cfg.swapRoles == 1
        root.addView(cbSwap)

        root.addView(button("Salvar ajustes") {
            saveAll()
            toast("Ajustes salvos")
        })
    }

    override fun onResume() {
        super.onResume()
        val overlay = Settings.canDrawOverlays(this)
        val a11y = AutoFishService.instance != null
        tvState.text = "Sobreposição: " + (if (overlay) "OK" else "FALTA") +
            "\nAcessibilidade: " + (if (a11y) "OK" else "FALTA") +
            "\nCalibração: " + (if (cfg.calibrated()) "OK" else "faça pelo painel (botão Calibrar)")
    }

    override fun onPause() {
        saveAll()
        super.onPause()
    }

    private fun saveAll() {
        for ((f, et) in inputs) {
            val v = et.text.toString().trim().toIntOrNull()
            if (v != null) f.set(v)
        }
        cfg.vertical = if (cbVertical.isChecked) 1 else 0
        cfg.holdTowardLow = if (cbToLow.isChecked) 1 else 0
        cfg.swapRoles = if (cbSwap.isChecked) 1 else 0
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    private fun start() {
        saveAll()
        if (!Settings.canDrawOverlays(this)) {
            toast("Falta a permissão de sobreposição de tela (passo 1)")
            return
        }
        if (AutoFishService.instance == null) {
            toast("Ative o serviço de Acessibilidade (passo 2)")
            return
        }
        val mpm = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        @Suppress("DEPRECATION")
        startActivityForResult(mpm.createScreenCaptureIntent(), 100)
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 100 && resultCode == RESULT_OK && data != null) {
            val i = Intent(this, BotService::class.java)
            i.putExtra("code", resultCode)
            i.putExtra("data", data)
            startForegroundService(i)
            moveTaskToBack(true)
        } else if (requestCode == 100) {
            toast("A captura de tela é necessária para reconhecer a pescaria")
        }
    }
}