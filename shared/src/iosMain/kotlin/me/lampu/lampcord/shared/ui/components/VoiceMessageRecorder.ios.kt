package me.lampu.lampcord.shared.ui.components

import androidx.compose.foundation.layout.size
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import me.lampu.lampcord.shared.model.PendingFile
import me.lampu.lampcord.shared.ui.icons.Icon
import me.lampu.lampcord.shared.ui.icons.Icons
import me.lampu.lampcord.shared.utils.getCurrentTimeMillis
import me.lampu.lampcord.shared.utils.showToast
import platform.AVFAudio.AVAudioQualityMedium
import platform.AVFAudio.AVAudioRecorder
import platform.AVFAudio.AVAudioSession
import platform.AVFAudio.AVAudioSessionCategory
import platform.AVFAudio.AVAudioSessionCategoryPlayAndRecord
import platform.AVFAudio.AVEncoderAudioQualityKey
import platform.AVFAudio.AVFormatIDKey
import platform.AVFAudio.AVNumberOfChannelsKey
import platform.AVFAudio.AVSampleRateKey
import platform.AVFAudio.setActive
import platform.CoreAudioTypes.kAudioFormatMPEG4AAC
import platform.Foundation.NSData
import platform.Foundation.NSFileManager
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSURL
import platform.Foundation.dataWithContentsOfFile
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue

private const val MAX_VOICE_BYTES = 50L * 1024L * 1024L

@OptIn(ExperimentalForeignApi::class)
@Composable
actual fun VoiceMessageRecorder(
    enabled: Boolean,
    buttonSize: Dp,
    iconSize: Dp,
    modifier: Modifier,
    onRecordingReady: (PendingFile) -> Unit,
) {
    var isRecording by remember { mutableStateOf(false) }
    var isRequestingPermission by remember { mutableStateOf(false) }
    var isDisposed by remember { mutableStateOf(false) }
    var recorder by remember { mutableStateOf<AVAudioRecorder?>(null) }
    var currentFilePath by remember { mutableStateOf<String?>(null) }
    var previousAudioCategory by remember { mutableStateOf<AVAudioSessionCategory?>(null) }

    fun cleanupRecorder(emitFile: Boolean) {
        val activeRecorder = recorder
        val path = currentFilePath
        val prevCategory = previousAudioCategory
        recorder = null
        currentFilePath = null
        previousAudioCategory = null
        isRecording = false
        runCatching {
            activeRecorder?.stop()
            if (prevCategory != null && prevCategory != AVAudioSessionCategoryPlayAndRecord) {
                AVAudioSession.sharedInstance().setCategory(prevCategory, null)
            }
        }
        if (emitFile && !isDisposed && path != null) {
            val data = NSData.dataWithContentsOfFile(path)
            val bytes = data?.toVoiceBytes()
            if (bytes != null && bytes.size > 512) {
                onRecordingReady(PendingFile("voice_${getCurrentTimeMillis()}.m4a", bytes))
                showToast("语音已录制，点击发送")
            } else {
                showToast("录音时间过短")
            }
        }
        if (path != null) {
            runCatching { NSFileManager.defaultManager.removeItemAtPath(path, null) }
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            isDisposed = true
            isRequestingPermission = false
            cleanupRecorder(emitFile = false)
        }
    }

    IconButton(
        enabled = enabled && !isRequestingPermission,
        onClick = {
            if (isRecording) {
                cleanupRecorder(emitFile = true)
            } else if (!isRequestingPermission) {
                isRequestingPermission = true
                val session = AVAudioSession.sharedInstance()
                session.requestRecordPermission { granted ->
                    dispatch_async(dispatch_get_main_queue()) {
                        isRequestingPermission = false
                        if (isDisposed) return@dispatch_async
                        if (!granted) {
                            showToast("请在系统设置中开启 QQCord 麦克风权限")
                            return@dispatch_async
                        }
                        runCatching {
                            cleanupRecorder(emitFile = false)
                            previousAudioCategory = session.category
                            session.setCategory(AVAudioSessionCategoryPlayAndRecord, null)
                            session.setActive(true, null)
                            val filePath = "${NSTemporaryDirectory()}qqcord_voice_${getCurrentTimeMillis()}.m4a"
                            currentFilePath = filePath
                            val url = NSURL.fileURLWithPath(filePath)
                            val settings: Map<Any?, *> = mapOf(
                                AVFormatIDKey to kAudioFormatMPEG4AAC,
                                AVSampleRateKey to 24000.0,
                                AVNumberOfChannelsKey to 1,
                                AVEncoderAudioQualityKey to AVAudioQualityMedium
                            )
                            val rec = AVAudioRecorder(uRL = url, settings = settings, error = null)
                            if (rec.prepareToRecord() && rec.record()) {
                                recorder = rec
                                isRecording = true
                                showToast("正在录音...再次点击完成")
                            } else {
                                cleanupRecorder(emitFile = false)
                                showToast("启动录音失败")
                            }
                        }.onFailure {
                            cleanupRecorder(emitFile = false)
                            showToast("启动录音失败：${it.message ?: "未知错误"}")
                        }
                    }
                }
            }
        },
        modifier = modifier.size(buttonSize),
        colors = IconButtonDefaults.iconButtonColors(
            containerColor = if (isRecording) MaterialTheme.colorScheme.error else Color.Transparent,
            contentColor = if (isRecording) Color.White else MaterialTheme.colorScheme.onSurfaceVariant
        )
    ) {
        Icon(
            imageVector = if (isRecording) Icons.Rounded.Check() else Icons.Rounded.Mic(),
            contentDescription = if (isRecording) "完成录音" else "录制语音消息",
            modifier = Modifier.size(iconSize)
        )
    }
}

@OptIn(ExperimentalForeignApi::class)
private fun NSData.toVoiceBytes(): ByteArray? {
    val rawLen = this.length.toLong()
    val rawPtr = this.bytes ?: return null
    if (rawLen <= 0L || rawLen > MAX_VOICE_BYTES) return null
    val len = rawLen.toInt()
    val out = ByteArray(len)
    out.usePinned { pinned ->
        platform.posix.memcpy(pinned.addressOf(0), rawPtr, len.toULong())
    }
    return out
}
