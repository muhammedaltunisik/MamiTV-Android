package com.nuvio.tv.ui.screens.player.audiosync.asr

import java.io.File

/** Keep speech detection and normal subtitle sync independent of the optional ASR runtime. */
internal object SharedRecognizer {
    const val isLoaded = false

    @Suppress("UNUSED_PARAMETER")
    fun acquire(modelDir: File, threads: Int, lowMemory: Boolean = false): SpeechToText? = null

    fun release() = Unit
}
