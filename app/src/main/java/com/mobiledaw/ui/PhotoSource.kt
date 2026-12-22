package com.mobiledaw.ui

import android.content.ActivityNotFoundException
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.FileProvider
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.mobiledaw.model.PhotoWord
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.File
import kotlin.coroutines.resume

/*
 * Phone side of the piano roll's Photo tool: taking or picking the picture, decoding it, and
 * reading the words in it (FL's note names and bar numbers). The web app has its own twin.
 */

/** Opens the camera or the picture picker; the picture's bytes come back to [onPicked]. */
class PhotoPickers(val canTakePhoto: Boolean, val takePhoto: () -> Unit, val choosePicture: () -> Unit)

@Composable
fun rememberPhotoPickers(onPicked: (ByteArray) -> Unit): PhotoPickers {
    val context = LocalContext.current
    val shot = remember { mutableStateOf<Uri?>(null) }
    val read = { uri: Uri -> runCatching { context.contentResolver.openInputStream(uri)?.use { it.readBytes() } }.getOrNull() }
    val choose = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        uri?.let(read)?.let(onPicked)
    }
    val take = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val uri = shot.value
        if (ok && uri != null) read(uri)?.let(onPicked)
    }
    return remember(context) {
        PhotoPickers(
            canTakePhoto = true,
            takePhoto = {
                val dir = File(context.cacheDir, "photos").apply { mkdirs() }
                val file = File(dir, "piano-roll-photo.jpg")
                val uri = FileProvider.getUriForFile(context, "${context.packageName}.exports", file)
                shot.value = uri
                // No camera app: pick a picture instead.
                try { take.launch(uri) } catch (_: ActivityNotFoundException) { choose.launch("image/*") }
            },
            choosePicture = { choose.launch("image/*") },
        )
    }
}

/** Decodes a JPEG/PNG (turned the way the camera held it), at most about [maxSide] px on its long side. */
fun decodePhoto(bytes: ByteArray, maxSide: Int): ImageBitmap? = runCatching {
    val bitmap: Bitmap = if (Build.VERSION.SDK_INT >= 28) {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(java.nio.ByteBuffer.wrap(bytes))) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val long = maxOf(info.size.width, info.size.height)
            if (long > maxSide) {
                val s = maxSide.toFloat() / long
                decoder.setTargetSize((info.size.width * s).toInt().coerceAtLeast(1), (info.size.height * s).toInt().coerceAtLeast(1))
            }
        }
    } else {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxSide) sample *= 2
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
    }
    val soft = if (bitmap.config == Bitmap.Config.ARGB_8888) bitmap else bitmap.copy(Bitmap.Config.ARGB_8888, false)
    soft.asImageBitmap()
}.getOrNull()

/** The words in the picture with their boxes (empty when the phone's text reader isn't ready). */
suspend fun readPhotoText(image: ImageBitmap): List<PhotoWord> = suspendCancellableCoroutine { cont ->
    try {
        val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        recognizer.process(InputImage.fromBitmap(image.asAndroidBitmap(), 0))
            .addOnSuccessListener { text ->
                val words = ArrayList<PhotoWord>()
                for (block in text.textBlocks) for (line in block.lines) {
                    for (el in line.elements) {
                        val box = el.boundingBox ?: continue
                        words += PhotoWord(el.text, box.left.toFloat(), box.top.toFloat(), box.right.toFloat(), box.bottom.toFloat())
                    }
                    // FL's "A♭6" can come back as two words ("A" "♭6"): the whole line counts too.
                    val box = line.boundingBox
                    if (line.elements.size > 1 && box != null) {
                        words += PhotoWord(line.text.replace(" ", ""), box.left.toFloat(), box.top.toFloat(), box.right.toFloat(), box.bottom.toFloat())
                    }
                }
                recognizer.close()
                if (cont.isActive) cont.resume(words)
            }
            .addOnFailureListener {
                recognizer.close()
                if (cont.isActive) cont.resume(emptyList())
            }
    } catch (_: Throwable) {
        if (cont.isActive) cont.resume(emptyList())
    }
}

/** The same for a picture made in the app, given as ARGB pixels. */
suspend fun readPhotoText(px: IntArray, w: Int, h: Int): List<PhotoWord> =
    readPhotoText(Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888).asImageBitmap())
