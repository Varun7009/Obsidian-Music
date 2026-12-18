package com.varun.obsidian.features.player

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.asComposeRenderEffect
import kotlinx.coroutines.launch

@Composable
fun BlurAnimatedDialogContent(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    val alphaAnim = remember { androidx.compose.animation.core.Animatable(0f) }
    val blurAnim = remember { androidx.compose.animation.core.Animatable(20f) }
    val scaleAnim = remember { androidx.compose.animation.core.Animatable(0.9f) }
    
    androidx.compose.runtime.LaunchedEffect(Unit) {
        launch {
            alphaAnim.animateTo(1f, animationSpec = androidx.compose.animation.core.spring(dampingRatio = 0.75f, stiffness = 400f))
        }
        launch {
            blurAnim.animateTo(0f, animationSpec = androidx.compose.animation.core.spring(dampingRatio = 0.75f, stiffness = 400f))
        }
        launch {
            scaleAnim.animateTo(1f, animationSpec = androidx.compose.animation.core.spring(dampingRatio = 0.55f, stiffness = 300f))
        }
    }
    
    Box(
        modifier = modifier.graphicsLayer {
            alpha = alphaAnim.value
            scaleX = scaleAnim.value
            scaleY = scaleAnim.value
            if (blurAnim.value > 0f && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                renderEffect = android.graphics.RenderEffect.createBlurEffect(
                    blurAnim.value, blurAnim.value, android.graphics.Shader.TileMode.CLAMP
                ).asComposeRenderEffect()
            }
        }
    ) {
        content()
    }
}
