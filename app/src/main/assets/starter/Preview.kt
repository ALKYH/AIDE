package dev.local.preview

import android.app.Activity
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

internal class Counter(initial: Int = 0) {
    var value = initial
        private set
    fun increment(): Int = ++value
}

class Preview : Activity() {
    private lateinit var counter: Counter

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        counter = Counter(state?.getInt("count") ?: 0)
        val value = TextView(this).apply {
            textSize = 32f
            text = counter.value.toString()
        }
        val record = Button(this).apply {
            text = "记录灵感"
            setOnClickListener { value.text = counter.increment().toString() }
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            addView(TextView(context).apply { text = "Kotlin 手记"; textSize = 24f })
            addView(value)
            addView(record)
        })
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putInt("count", counter.value)
        super.onSaveInstanceState(outState)
    }
}
