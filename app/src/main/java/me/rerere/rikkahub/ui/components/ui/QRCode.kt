package me.rerere.rikkahub.ui.components.ui

import androidx.compose.foundation.Image
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.graphics.toArgb
import androidx.core.graphics.createBitmap
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter

@Composable
fun QRCode(
    value: String,
    modifier: Modifier = Modifier,
    size: Int = 512,
    color: Color = Color.Unspecified,
    backgroundColor: Color = Color.Unspecified
) {
    val actualColor = color.takeOrElse { MaterialTheme.colorScheme.secondary }
    val actualBackgroundColor = backgroundColor.takeOrElse { Color.Transparent }

    val qrCodeWriter = remember { QRCodeWriter() }
    val bitMatrix = remember(value, size) {
        qrCodeWriter.encode(value, BarcodeFormat.QR_CODE, size, size)
    }
    val imageBitmap = remember(bitMatrix, size, actualColor, actualBackgroundColor) {
        val fgArgb = actualColor.toArgb()
        val bgArgb = actualBackgroundColor.toArgb()
        val pixels = IntArray(size * size)
        for (y in 0 until size) {
            val rowOffset = y * size
            for (x in 0 until size) {
                pixels[rowOffset + x] = if (bitMatrix[x, y]) fgArgb else bgArgb
            }
        }
        createBitmap(size, size).apply {
            setPixels(pixels, 0, size, 0, 0, size, size)
        }.asImageBitmap()
    }
    Image(
        bitmap = imageBitmap,
        contentDescription = "qrcode:$value",
        modifier = modifier
    )
}
