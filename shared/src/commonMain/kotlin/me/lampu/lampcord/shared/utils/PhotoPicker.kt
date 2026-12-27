package me.lampu.lampcord.shared.utils

import androidx.compose.runtime.Composable

@Composable
expect fun PlatformPhotoPicker(
    show: Boolean,
    onMediaSelected: (List<Pair<String, ByteArray>>) -> Unit,
    onDismiss: () -> Unit
)
