package me.lampu.lampcord.shared.utils

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.uikit.LocalUIViewController
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import platform.Foundation.NSData
import platform.PhotosUI.PHPickerConfiguration
import platform.PhotosUI.PHPickerFilter
import platform.PhotosUI.PHPickerResult
import platform.PhotosUI.PHPickerViewController
import platform.PhotosUI.PHPickerViewControllerDelegateProtocol
import platform.UIKit.UIAdaptivePresentationControllerDelegateProtocol
import platform.UIKit.UIPresentationController
import platform.UIKit.presentationController
import platform.UniformTypeIdentifiers.UTTypeGIF
import platform.UniformTypeIdentifiers.UTTypeImage
import platform.UniformTypeIdentifiers.UTTypePNG
import platform.darwin.NSObject
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue

private const val MAX_PHOTO_BYTES = 50L * 1024L * 1024L

@OptIn(ExperimentalForeignApi::class)
@Composable
actual fun PlatformPhotoPicker(
    show: Boolean,
    onMediaSelected: (List<Pair<String, ByteArray>>) -> Unit,
    onDismiss: () -> Unit
) {
    val presenter = LocalUIViewController.current
    val delegate = remember {
        object : NSObject(), PHPickerViewControllerDelegateProtocol, UIAdaptivePresentationControllerDelegateProtocol {
            var generation: Long = 0L
            var onPicked: ((List<Pair<String, ByteArray>>) -> Unit)? = null
            var onClosed: (() -> Unit)? = null

            override fun presentationControllerDidDismiss(presentationController: UIPresentationController) {
                onClosed?.invoke()
            }

            override fun picker(picker: PHPickerViewController, didFinishPicking: List<*>) {
                picker.dismissViewControllerAnimated(true, completion = null)
                val items = didFinishPicking.filterIsInstance<PHPickerResult>()
                if (items.isEmpty()) {
                    onClosed?.invoke()
                    return
                }
                val captureGen = generation
                val collected = mutableListOf<Pair<Int, Pair<String, ByteArray>>>()
                var remaining = items.size
                val ts = getCurrentTimeMillis()
                items.forEachIndexed { idx, result ->
                    val provider = result.itemProvider
                    val (typeId, ext) = when {
                        provider.hasItemConformingToTypeIdentifier(UTTypeGIF.identifier) -> UTTypeGIF.identifier to "gif"
                        provider.hasItemConformingToTypeIdentifier(UTTypePNG.identifier) -> UTTypePNG.identifier to "png"
                        else -> UTTypeImage.identifier to "jpg"
                    }
                    val suggested = provider.suggestedName?.takeIf { it.isNotBlank() } ?: "photo_${ts}_${idx + 1}"
                    val fileName = if (suggested.contains('.')) suggested else "$suggested.$ext"

                    provider.loadDataRepresentationForTypeIdentifier(typeId) { data: NSData?, _ ->
                        val bytes = data?.toKotlinBytes()
                        dispatch_async(dispatch_get_main_queue()) {
                            if (generation != captureGen) return@dispatch_async
                            if (bytes != null && bytes.isNotEmpty()) {
                                collected.add(idx to (fileName to bytes))
                            }
                            remaining -= 1
                            if (remaining <= 0) {
                                val ordered = collected.sortedBy { it.first }.map { it.second }
                                if (ordered.isNotEmpty()) {
                                    onPicked?.invoke(ordered)
                                }
                                onClosed?.invoke()
                            }
                        }
                    }
                }
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            delegate.generation += 1L
            delegate.onPicked = null
            delegate.onClosed = null
        }
    }

    LaunchedEffect(show) {
        if (!show) return@LaunchedEffect
        if (presenter.presentedViewController != null) {
            onDismiss()
            return@LaunchedEffect
        }
        delegate.generation += 1L
        delegate.onPicked = onMediaSelected
        delegate.onClosed = onDismiss

        val config = PHPickerConfiguration().apply {
            selectionLimit = 10
            filter = PHPickerFilter.imagesFilter()
        }
        val picker = PHPickerViewController(configuration = config)
        picker.delegate = delegate
        picker.presentationController?.delegate = delegate
        presenter.presentViewController(picker, animated = true, completion = null)
    }
}

@OptIn(ExperimentalForeignApi::class)
private fun NSData.toKotlinBytes(): ByteArray? {
    val rawLen = this.length.toLong()
    val rawPtr = this.bytes ?: return null
    if (rawLen <= 0L || rawLen > MAX_PHOTO_BYTES) return null
    val len = rawLen.toInt()
    val out = ByteArray(len)
    out.usePinned { pinned ->
        platform.posix.memcpy(pinned.addressOf(0), rawPtr, len.toULong())
    }
    return out
}
