package com.sarotech.photualbums

import android.net.Uri

data class GalleryPhoto(
    val id: Long,
    val uri: Uri,
    val displayName: String,
    val dateAdded: Long
)

enum class BokehShape(val label: String) {
    SONNAR_CIRCLE("Sonnar Circle"),
    BIOTAR_SWIRL("Biotar Swirl"),
    HEXAGON_LENS("Hexagon Lens")
}

data class EditState(
    val brightness: Float = 0f,
    val contrast: Float = 1f,
    val warmth: Float = 0.1f,
    val saturation: Float = 1.05f,
    val rotationDeg: Int = 0,
    val portraitEnabled: Boolean = true,
    val autoDetection: Boolean = true,
    val focusX: Float = 0.5f,
    val focusY: Float = 0.45f,
    val blurStrength: Float = 0.72f,
    val bokehStrength: Float = 0.65f,
    val bokehShape: BokehShape = BokehShape.SONNAR_CIRCLE,
    val bokehShapeSize: Float = 0.55f
)
