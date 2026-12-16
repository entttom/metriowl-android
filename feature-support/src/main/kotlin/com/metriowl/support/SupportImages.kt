package com.metriowl.support

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.window.Dialog
import com.metriowl.core.*
import com.metriowl.designsystem.*
import kotlinx.coroutines.*
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import kotlin.math.roundToInt

internal class PreparedPhoto(private val jpeg: ByteArray, val preview: Bitmap) {
    private var uploaded: String? = null

    suspend fun upload(send: suspend (ByteArray) -> String): String =
        uploaded ?: send(jpeg).ifBlank { throw Failure(502) }.also { uploaded = it }
}

internal fun imageSize(width: Int, height: Int, bound: Int): Pair<Int, Int> {
    require(width > 0 && height > 0 && bound > 0)
    val ratio = minOf(1.0, bound.toDouble() / maxOf(width, height))
    return maxOf(1, (width * ratio).roundToInt()) to maxOf(1, (height * ratio).roundToInt())
}

internal fun decodeImage(source: ImageDecoder.Source): Bitmap = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
    val size = info.size
    val (width, height) = imageSize(size.width, size.height, 1800)
    decoder.setTargetSize(width, height)
    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
}

private fun Bitmap.bounded(bound: Int): Bitmap {
    val (targetWidth, targetHeight) = imageSize(width, height, bound)
    return Bitmap.createScaledBitmap(this, targetWidth, targetHeight, true)
}

// Re-encode rather than uploading original camera files. Bound pixels at decode
// time, then reduce quality and dimensions until the instance's actual cap is met.
internal fun preparePhoto(bitmap: Bitmap, maxBytes: Int): PreparedPhoto {
    for (side in listOf(1800, 1200, 800, 480, 240, 120)) {
        val scaled = bitmap.bounded(side)
        for (quality in listOf(86, 70, 50)) {
            val out = ByteArrayOutputStream()
            require(scaled.compress(Bitmap.CompressFormat.JPEG, quality, out))
            if (out.size() in 1..maxBytes) return PreparedPhoto(out.toByteArray(), scaled.bounded(160))
        }
    }
    throw Failure(413)
}

@Composable internal fun ImageAttachment(id: String) {
    val api = Api.current
    val a = Session.current
    var image by remember(a, id) { mutableStateOf<Bitmap?>(null) }
    val run = action()
    val label = tr("View image", "Bild ansehen")
    TextButton({ run {
        image = withContext(Dispatchers.IO) {
            decodeImage(ImageDecoder.createSource(ByteBuffer.wrap(api.picture(a, id))))
        }
    } }, enabled = Online.current) { Text(label) }
    image?.let { bitmap ->
        Dialog({ image = null }) {
            var zoom by remember { mutableFloatStateOf(1f) }
            var pan by remember { mutableStateOf(Offset.Zero) }
            val transform = rememberTransformableState { scale, offset, _ ->
                zoom = (zoom * scale).coerceIn(1f, 5f)
                pan = if (zoom == 1f) Offset.Zero else pan + offset
            }
            Surface {
                Column {
                    Box(Modifier.fillMaxWidth().weight(1f).graphicsLayer { clip = true }) {
                        Image(bitmap.asImageBitmap(), label, Modifier.fillMaxSize()
                            .graphicsLayer(scaleX = zoom, scaleY = zoom, translationX = pan.x, translationY = pan.y)
                            .transformable(transform))
                    }
                    Actions {
                        TextButton({ zoom = (zoom + 1f).coerceAtMost(5f) }) { Text(tr("Zoom in", "Vergrößern")) }
                        TextButton({ zoom = 1f; pan = Offset.Zero }) { Text(tr("Reset", "Zurücksetzen")) }
                        TextButton({ image = null }) { Text(tr("Close", "Schließen")) }
                    }
                }
            }
        }
    }
}
