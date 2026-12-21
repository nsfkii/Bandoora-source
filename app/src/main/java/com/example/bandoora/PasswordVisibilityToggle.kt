package com.example.bandoora

import android.text.method.HideReturnsTransformationMethod
import android.text.method.PasswordTransformationMethod
import android.view.MotionEvent
import android.widget.EditText
import android.widget.ImageButton

/** Small accessible toggle that preserves the existing Bandoora input appearance. */
object PasswordVisibilityToggle {
    fun bind(input: EditText, toggle: ImageButton) {
        var visible = false
        var inputHadFocus = false
        toggle.contentDescription = "Lihat password"
        toggle.setImageResource(R.drawable.ic_visibility)
        toggle.setOnTouchListener { _, event ->
            if (event.action == MotionEvent.ACTION_DOWN) inputHadFocus = input.hasFocus()
            false
        }
        toggle.setOnClickListener {
            val cursor = input.selectionStart.coerceAtLeast(0)
            visible = !visible
            input.transformationMethod = if (visible) {
                HideReturnsTransformationMethod.getInstance()
            } else {
                PasswordTransformationMethod.getInstance()
            }
            input.setSelection(cursor.coerceAtMost(input.text?.length ?: 0))
            toggle.setImageResource(if (visible) R.drawable.ic_visibility_off else R.drawable.ic_visibility)
            toggle.contentDescription = if (visible) "Sembunyikan password" else "Lihat password"
            if (inputHadFocus) input.requestFocus()
        }
    }
}
