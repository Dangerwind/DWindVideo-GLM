package dev.dwind.motion

import android.app.Activity
import android.os.Bundle

/** Minimal window host for instrumented engine tests that need a live view hierarchy. */
class EmptyHostActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
    }
}
