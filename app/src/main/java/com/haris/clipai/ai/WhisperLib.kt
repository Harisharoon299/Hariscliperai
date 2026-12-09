package com.haris.clipai.ai

/** Thin JNI bridge to whisper.cpp (built from source by CMake). */
object WhisperLib {
    init {
        System.loadLibrary("harisjni")
    }

    external fun initContext(modelPath: String): Long
    external fun freeContext(ctx: Long)
    external fun transcribe(ctx: Long, threads: Int, language: String, samples: FloatArray): Int
    external fun progress(): Int
    external fun requestAbort()
    external fun segmentCount(ctx: Long): Int
    external fun segmentText(ctx: Long, index: Int): ByteArray
    external fun segmentStart(ctx: Long, index: Int): Long
    external fun segmentEnd(ctx: Long, index: Int): Long
}
