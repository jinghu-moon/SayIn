package seeyuer.sayin.designsystem

import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.ui.unit.IntOffset

internal fun AnimatedContentTransitionScope<*>.slideBetweenPages(fromRight: Boolean): ContentTransform {
    val direction = if (fromRight) 1 else -1
    val motion = spring<IntOffset>(dampingRatio = 0.86f, stiffness = Spring.StiffnessMediumLow)
    return (slideInHorizontally(motion) { width -> direction * width } togetherWith
        slideOutHorizontally(motion) { width -> -direction * width }).using(SizeTransform(clip = false))
}
