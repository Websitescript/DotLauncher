package com.falah.dotlauncher

import android.view.MotionEvent
import android.view.View
import android.view.animation.OvershootInterpolator

object Anim {
    var entry = false
    val fresh = HashSet<String>()
}

fun View.pressable(target: View = this): View {
    setOnTouchListener { _, e ->
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> target.animate().scaleX(.93f).scaleY(.93f).setDuration(90).start()
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                target.animate().scaleX(1f).scaleY(1f).setDuration(240).setInterpolator(OvershootInterpolator(2.5f)).start()
        }
        false
    }
    return this
}
