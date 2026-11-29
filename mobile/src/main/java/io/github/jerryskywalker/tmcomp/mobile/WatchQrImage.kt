package io.github.jerryskywalker.tmcomp.mobile

import android.content.ContentResolver
import android.graphics.BitmapFactory
import android.net.Uri
import com.google.zxing.BinaryBitmap
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import io.github.jerryskywalker.tmcomp.core.WatchPairingCode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Decode in memory through the system picker. The image is never imported into app storage. */
internal suspend fun readWatchQrImage(resolver: ContentResolver, uri: Uri): WatchPairingCode = withContext(Dispatchers.IO) {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
    require(bounds.outWidth > 0 && bounds.outHeight > 0) { "无法打开配对码图片" }
    val options = BitmapFactory.Options()
    while (maxOf(bounds.outWidth, bounds.outHeight) / options.inSampleSize.coerceAtLeast(1) > 2048) {
        options.inSampleSize = options.inSampleSize.coerceAtLeast(1) * 2
    }
    val image = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
        ?: throw IllegalArgumentException("无法打开配对码图片")
    try {
        val pixels = IntArray(image.width * image.height)
        image.getPixels(pixels, 0, image.width, 0, 0, image.width, image.height)
        val source = RGBLuminanceSource(image.width, image.height, pixels)
        val reader = QRCodeReader()
        val code = try { reader.decode(BinaryBitmap(HybridBinarizer(source))).text }
        catch (_: com.google.zxing.ReaderException) { throw IllegalArgumentException("图片里没有可读取的二维码") }
        WatchPairingCode.parse(code)
    } finally {
        image.recycle()
    }
}
