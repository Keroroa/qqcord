package me.lampu.lampcord.shared.utils

import androidx.compose.runtime.Composable
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import platform.Foundation.NSData
import platform.UIKit.UIImageJPEGRepresentation
import platform.UIKit.UIImagePNGRepresentation
import platform.UIKit.UIPasteboard

private const val MAX_CLIPBOARD_BYTES = 50L * 1024L * 1024L

@OptIn(ExperimentalForeignApi::class)
actual fun getClipboardFiles(): List<Pair<String, ByteArray>> {
    val pb = UIPasteboard.generalPasteboard()
    val ts = getCurrentTimeMillis()
    val rawCandidates = listOf(
        "com.compuserve.gif" to "gif",
        "public.png" to "png",
        "public.jpeg" to "jpg"
    )
    for ((uti, ext) in rawCandidates) {
        val data = pb.dataForPasteboardType(uti)
        val bytes = data?.toByteArraySafe()
        if (bytes != null && bytes.isNotEmpty()) {
            return listOf("clipboard_$ts.$ext" to bytes)
        }
    }
    val img = pb.image ?: return emptyList()
    val pngBytes = UIImagePNGRepresentation(img)?.toByteArraySafe()
    if (pngBytes != null && pngBytes.isNotEmpty()) {
        return listOf("clipboard_$ts.png" to pngBytes)
    }
    val jpgBytes = UIImageJPEGRepresentation(img, 0.92)?.toByteArraySafe()
    if (jpgBytes != null && jpgBytes.isNotEmpty()) {
        return listOf("clipboard_$ts.jpg" to jpgBytes)
    }
    return emptyList()
}

@OptIn(ExperimentalForeignApi::class)
private fun NSData.toByteArraySafe(): ByteArray? {
    val rawLen = this.length.toLong()
    val ptr = this.bytes ?: return null
    if (rawLen <= 0L || rawLen > MAX_CLIPBOARD_BYTES) return null
    val len = rawLen.toInt()
    val out = ByteArray(len)
    out.usePinned { pinned ->
        platform.posix.memcpy(pinned.addressOf(0), ptr, len.toULong())
    }
    return out
}

actual fun setClipboardText(text: String) {
    UIPasteboard.generalPasteboard().string = text
}

@Composable
actual fun ProvideClipboard() = Unit
