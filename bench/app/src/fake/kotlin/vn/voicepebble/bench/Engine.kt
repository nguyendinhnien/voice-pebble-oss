package vn.voicepebble.bench

import android.content.Context
import vn.voicepebble.bench.core.Engines
import vn.voicepebble.bench.core.FakeEngines

/** The variant without a model. Its numbers are no evidence about translation. */
@Suppress("UNUSED_PARAMETER")
internal fun engines(context: Context, files: Files): Engines = FakeEngines()
