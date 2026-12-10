package com.mobiledivecontrol.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.mobiledivecontrol.BuildConfig
import com.mobiledivecontrol.theme.DiveColors

/**
 * Development builds only. The camera's own notes (a setting this pipeline lacks, "Stop recording
 * before ...", a camera error) are drawn in the centre banner's frame, over it, and MENU/OK
 * dismisses them. A release build compiles [BuildConfig.ENGINEERING] to false and shows none.
 *
 * To take the feature out of the code: delete this file and its call in CameraHudOverlay, the
 * `developerWarning` arguments in DiveControlScreen and MainActivity, `developerWarningVisible`
 * in DiveViewModel, ControlCore and InputRouter, and `RouteDecision.clearWarning`.
 *
 * [onShown] reports whether the banner is on screen, so the input router gives it the OK press
 * only while it is.
 */
@Composable
internal fun DeveloperWarningBanner(message: String?, onShown: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    if (!BuildConfig.ENGINEERING) return
    val shown = !message.isNullOrBlank()
    val report by rememberUpdatedState(onShown)
    DisposableEffect(shown) {
        report(shown)
        onDispose { report(false) }
    }
    if (message.isNullOrBlank()) return
    // Opaque: the banner underneath must not read through this one.
    MessageBanner(DiveColors.Warning, modifier, border = BorderStroke(1.dp, DiveColors.DeepBlack.copy(alpha = 0.65f))) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
        ) {
            Text(message, color = DiveColors.TextPrimary, style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
            Text("MENU/OK dismisses", color = DiveColors.TextPrimary, style = MaterialTheme.typography.labelMedium,
                textAlign = TextAlign.Center)
        }
    }
}
