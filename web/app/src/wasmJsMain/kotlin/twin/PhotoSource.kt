package com.mobiledaw.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import com.mobiledaw.model.PhotoWord

/*
 * Web version of the Android file: the browser's picker (phones offer the camera there too),
 * Skia decodes the picture, and there's no text reader, so the notes' pitch comes from the
 * piano keys in the picture and the bars from the grid lines.
 */

class PhotoPickers(val canTakePhoto: Boolean, val takePhoto: () -> Unit, val choosePicture: () -> Unit)

@Composable
fun rememberPhotoPickers(onPicked: (ByteArray) -> Unit): PhotoPickers = remember {
    val pick = {
        com.mobiledaw.web.Picker.pickFiles("image/*", multiple = false) { uris ->
            uris.firstOrNull()?.let { com.mobiledaw.web.Picked.bytes(it) }?.let(onPicked)
        }
    }
    PhotoPickers(canTakePhoto = false, takePhoto = pick, choosePicture = pick)
}

fun decodePhoto(bytes: ByteArray, maxSide: Int): ImageBitmap? =
    runCatching { org.jetbrains.skia.Image.makeFromEncoded(bytes).toComposeImageBitmap() }.getOrNull()

suspend fun readPhotoText(image: ImageBitmap): List<PhotoWord> = emptyList()

suspend fun readPhotoText(px: IntArray, w: Int, h: Int): List<PhotoWord> = emptyList()
