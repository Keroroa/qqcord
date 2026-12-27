package me.lampu.lampcord.shared.utils

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.concurrent.Volatile

/**
 * Lightweight in-app toast bus used on platforms without a native system Toast (iOS / Desktop),
 * displaying a sleek translucent top pill below the status bar / Dynamic Island.
 */
object InAppToastBus {
    private val lock = PlatformLock()
    private var seq = 0L
    private val _current = MutableStateFlow<Pair<Long, String>?>(null)
    val current: StateFlow<Pair<Long, String>?> = _current.asStateFlow()

    fun show(message: String) {
        val clean = message.trim()
        if (clean.isEmpty()) return
        val id = platformSynchronized(lock) { ++seq }
        _current.value = id to clean
    }

    fun dismissIfMatches(id: Long) {
        val cur = _current.value
        if (cur != null && cur.first == id) {
            _current.value = null
        }
    }
}

@Composable
fun InAppToastOverlay(modifier: Modifier = Modifier) {
    val active by InAppToastBus.current.collectAsState()

    LaunchedEffect(active?.first) {
        val id = active?.first ?: return@LaunchedEffect
        delay(2300L)
        InAppToastBus.dismissIfMatches(id)
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .statusBarsPadding()
            .padding(top = 12.dp, start = 20.dp, end = 20.dp)
            .zIndex(999f),
        contentAlignment = Alignment.TopCenter
    ) {
        AnimatedVisibility(
            visible = active != null,
            enter = fadeIn() + slideInVertically(initialOffsetY = { -it / 2 }),
            exit = fadeOut() + slideOutVertically(targetOffsetY = { -it / 2 })
        ) {
            val text = active?.second.orEmpty()
            Surface(
                shape = RoundedCornerShape(22.dp),
                color = Color(0xE61C1E24),
                shadowElevation = 8.dp
            ) {
                Text(
                    text = text,
                    color = Color.White,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 9.dp)
                )
            }
        }
    }
}
