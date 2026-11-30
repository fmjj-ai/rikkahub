package me.rerere.rikkahub.ui.components.ui

import android.app.Activity
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.view.drawToBitmap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.math.roundToInt

private val MAX_HEIGHT = 10000.dp
private val MAX_WIDTH = 10000.dp

val LocalExportContext = staticCompositionLocalOf { false }

/**
 * Draws an arbitrary composable into a bitmap
 * mainScope has to be Dispatcher.Main because it has to perform
 * layout and measurement calculations on the UI thread.
 */
class BitmapComposer(private val mainScope: CoroutineScope) {
    /**
     * Renders an arbitrary Composable View into a Bitmap.
     *
     * @param activity The host activity that is needed to attach the composable content to the view hierarchy.
     * @param width Optional width of the bitmap in device-independent pixels. Try to provide
     * a width or height value for better results.
     * @param height Optional height of the bitmap in device-independent pixels. Try to provide
     * a width or height value for better results.
     * @param screenDensity screen density to interpret the width and height.
     * @param content An arbitrary composable content to render.
     * @return A Bitmap representing the rendered Composable content.
     */
    suspend fun composableToBitmap(
        activity: Activity,
        width: Dp? = null,
        height: Dp? = null,
        screenDensity: Density,
        content: @Composable () -> Unit
    ): Bitmap = suspendCancellableCoroutine { continuation ->
        mainScope.launch {
            // Step 1: Interpret the pixels while taking into account the screen density
            val contentWidthInPixels = (screenDensity.density * (width ?: MAX_WIDTH).value).roundToInt()
            val contentHeightInPixels = (screenDensity.density * (height ?: MAX_HEIGHT).value).roundToInt()

            // Step 2: Create a container to hold the ComposeView temporarily
            val composeViewContainer = FrameLayout(activity).apply {
                layoutParams = ViewGroup.LayoutParams(contentWidthInPixels, contentHeightInPixels)
                visibility = View.INVISIBLE // Keep it invisible
            }

            // Step 3: Create and configure the ComposeView using the activity
            val composeView = ComposeView(activity).apply {
                setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
                setContent {
                    CompositionLocalProvider(LocalExportContext provides true) {
                        content()
                    }
                }
            }

            // add the composable view to the container
            composeViewContainer.addView(composeView)

            val decorView = activity.window.decorView as ViewGroup
            val handler = Handler(Looper.getMainLooper())
            decorView.addView(composeViewContainer)

            fun removeContainer() {
                if (composeViewContainer.parent === decorView) {
                    decorView.removeView(composeViewContainer)
                }
            }

            continuation.invokeOnCancellation {
                handler.removeCallbacksAndMessages(null)
                if (Looper.myLooper() == Looper.getMainLooper()) {
                    removeContainer()
                } else {
                    handler.post { removeContainer() }
                }
            }

            val widthMeasureSpecs = if (width == null) {
                View.MeasureSpec.AT_MOST
            } else {
                View.MeasureSpec.EXACTLY
            }

            val heightMeasureSpecs = if (height == null) {
                View.MeasureSpec.AT_MOST
            } else {
                View.MeasureSpec.EXACTLY
            }

            handler.post {
                if (!continuation.isActive) {
                    removeContainer()
                    return@post
                }
                composeViewContainer.measure(
                    View.MeasureSpec.makeMeasureSpec(contentWidthInPixels, widthMeasureSpecs),
                    View.MeasureSpec.makeMeasureSpec(contentHeightInPixels, heightMeasureSpecs)
                )
                composeViewContainer.layout(0, 0, contentWidthInPixels, contentHeightInPixels)

                handler.postDelayed({
                    if (!continuation.isActive) {
                        removeContainer()
                        return@postDelayed
                    }
                    try {
                        composeViewContainer.measure(
                            View.MeasureSpec.makeMeasureSpec(contentWidthInPixels, widthMeasureSpecs),
                            View.MeasureSpec.makeMeasureSpec(contentHeightInPixels, heightMeasureSpecs)
                        )
                        val actualWidth = composeViewContainer.measuredWidth
                        val actualHeight = composeViewContainer.measuredHeight
                        composeViewContainer.layout(0, 0, actualWidth, actualHeight)

                        val bitmap = composeView.drawToBitmap()
                        if (continuation.isActive) {
                            continuation.resume(bitmap)
                        } else {
                            bitmap.recycle()
                        }
                    } catch (t: Throwable) {
                        if (continuation.isActive) {
                            continuation.resumeWith(Result.failure(t))
                        }
                    } finally {
                        removeContainer()
                    }
                }, 100)
            }
        }
    }
}
