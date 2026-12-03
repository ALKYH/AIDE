package com.alky.aide

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.view.animation.PathInterpolator
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.splashscreen.SplashScreenViewProvider

@Composable
fun AideWordmark(modifier: Modifier = Modifier) {
    val outlines = listOf(R.string.aide_letter_a, R.string.aide_letters_ide).map {
        val data = stringResource(it)
        remember(data) { PathParser().parsePathString(data).toPath().apply { fillType = PathFillType.EvenOdd } }
    }
    val green = colorResource(R.color.aide_green)
    val ink = MaterialTheme.colorScheme.onSurface
    Canvas(modifier.size(72.dp, 21.dp).semantics { contentDescription = "AIDE" }) {
        scale(size.width / 96f, size.height / 28f, Offset.Zero) {
            drawPath(outlines[0], green)
            drawPath(outlines[1], ink)
        }
    }
}

internal fun SplashScreenViewProvider.exitTo(target: Rect?, onFrame: (Float, Float) -> Unit) {
    if (target == null || target.isEmpty || iconView.width == 0 || !ValueAnimator.areAnimatorsEnabled()) {
        onFrame(1f,1f)
        remove()
        return
    }
    val icon = iconView
    val position = IntArray(2).also { icon.getLocationInWindow(it) }
    val dx = target.center.x - (position[0] + icon.width / 2f)
    val dy = target.center.y - (position[1] + icon.height / 2f)
    // The 288-unit splash drawable has 168 units of visible lettering.
    val endScale = target.width / (icon.width * (168f / 288f))
    onFrame(0f,0f)
    ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 480
        interpolator = PathInterpolator(0.35f, 0f, 0.15f, 1f)
        addUpdateListener {
            val t = it.animatedValue as Float
            icon.translationX = dx * t
            icon.translationY = dy * t
            icon.scaleX = 1f + (endScale - 1f) * t
            icon.scaleY = icon.scaleX
            view.background?.mutate()?.alpha = (255 * (1f - t)).toInt()
            val handoff = ((t - .8f) / .2f).coerceIn(0f, 1f)
            icon.alpha = 1f - handoff
            onFrame(handoff,((t-.12f)/.76f).coerceIn(0f,1f))
        }
        addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                onFrame(1f,1f)
                remove()
            }
        })
        start()
    }
}
