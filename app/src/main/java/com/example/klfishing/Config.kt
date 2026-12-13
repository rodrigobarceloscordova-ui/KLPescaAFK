package com.example.klfishing

import android.content.Context
import android.content.SharedPreferences
import kotlin.properties.ReadWriteProperty
import kotlin.reflect.KProperty

private class IntPref(
    private val p: SharedPreferences,
    private val key: String,
    private val def: Int
) : ReadWriteProperty<Any?, Int> {
    override fun getValue(thisRef: Any?, property: KProperty<*>): Int = p.getInt(key, def)
    override fun setValue(thisRef: Any?, property: KProperty<*>, value: Int) {
        p.edit().putInt(key, value).apply()
    }
}

/** Todas as configurações ficam salvas no próprio aparelho. */
class Config(ctx: Context) {
    private val p: SharedPreferences = ctx.getSharedPreferences("cfg", Context.MODE_PRIVATE)

    // Calibração (coordenadas reais da tela, em paisagem)
    var actionX by IntPref(p, "ax", -1)
    var actionY by IntPref(p, "ay", -1)
    var regionL by IntPref(p, "rl", -1)
    var regionT by IntPref(p, "rt", -1)
    var regionR by IntPref(p, "rr", -1)
    var regionB by IntPref(p, "rb", -1)
    var controlledColor by IntPref(p, "cc", 0xFF2ECC40.toInt())
    var targetColor by IntPref(p, "tc", 0xFFFFFFFF.toInt())

    // Intervalos
    var castHoldMs by IntPref(p, "castHold", 900)
    var afterCastMs by IntPref(p, "afterCast", 1500)
    var scanMs by IntPref(p, "scan", 100)
    var pulseMs by IntPref(p, "pulse", 120)
    var endGraceMs by IntPref(p, "endGrace", 1500)
    var betweenMs by IntPref(p, "between", 2000)
    var jitterPct by IntPref(p, "jitter", 20)
    var biteTimeoutSec by IntPref(p, "biteTimeout", 45)
    var miniTimeoutSec by IntPref(p, "miniTimeout", 90)

    // Detecção
    var colorTol by IntPref(p, "tol", 60)
    var minPixels by IntPref(p, "minPx", 12)
    var vertical by IntPref(p, "vert", 1)
    var holdTowardLow by IntPref(p, "toLow", 1)
    var swapRoles by IntPref(p, "swap", 0)

    fun calibrated(): Boolean =
        actionX >= 0 && actionY >= 0 && regionR > regionL && regionB > regionT && regionL >= 0 && regionT >= 0
}