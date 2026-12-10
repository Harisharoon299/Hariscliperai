package com.haris.clipai.vision

enum class FaceKind { SUBJECT, OVERLAY }

/** One detected face; all values are fractions (0..1) of the frame. */
data class FaceHit(val tMs: Long, val cx: Float, val cy: Float, val w: Float, val h: Float)

data class FaceTrack(
    val projectId: String,
    val startMs: Long,
    val endMs: Long,
    /** Detections that belong to the main face / facecam, ordered by time. */
    val hits: List<FaceHit>,
    val sampleCount: Int,
    val centerX: Float,
    val centerY: Float,
    val faceW: Float,
    val faceH: Float,
    val kind: FaceKind
)
