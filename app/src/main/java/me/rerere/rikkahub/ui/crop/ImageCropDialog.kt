package me.rerere.rikkahub.ui.crop

import android.graphics.Bitmap
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.FilterChip
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.rerere.rikkahub.R

/**
 * 全屏的图片裁剪：拖动、缩放图片，拖框的边角调整范围，可以旋转 90°。
 *
 * @param image 要裁剪的图片
 * @param onConfirm 裁好的图片，长边不超过 [maxResultSize]，由调用方负责存下来
 * @param aspectRatio 固定的宽高比（宽 / 高），比如头像传 1f；为空时可以自由裁剪，也可以在底部选比例
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ImageCropDialog(
    image: Uri,
    onDismiss: () -> Unit,
    onConfirm: (Bitmap) -> Unit,
    aspectRatio: Float? = null,
    maxResultSize: Int = 4096,
    busy: Boolean = false,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val currentOnDismiss by rememberUpdatedState(onDismiss)
    var state by remember(image) { mutableStateOf<ImageCropState?>(null) }
    var cropping by remember { mutableStateOf(false) }

    val loadFailed = stringResource(R.string.image_crop_load_failed)
    val cropFailed = stringResource(R.string.image_crop_failed)
    LaunchedEffect(image, aspectRatio, maxResultSize) {
        val loaded = loadCropImage(context, image, maxResultSize)
        if (loaded != null) {
            state = ImageCropState(loaded.bitmap, loaded.preview, aspectRatio)
        } else {
            // 应用内的提示显示在对话框这个窗口的下面，看不到，这里用系统的
            Toast.makeText(context, loadFailed, Toast.LENGTH_SHORT).show()
            currentOnDismiss()
        }
    }

    fun confirm(state: ImageCropState) {
        if (cropping || busy) return
        cropping = true
        scope.launch {
            try {
                val cropped = withContext(Dispatchers.Default) { state.crop(maxResultSize) }
                onConfirm(cropped)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                Toast.makeText(context, cropFailed, Toast.LENGTH_SHORT).show()
            } finally {
                cropping = false
            }
        }
    }

    Dialog(
        onDismissRequest = { if (!cropping && !busy) onDismiss() },
        properties = DialogProperties(
            dismissOnClickOutside = false,
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        // 对话框有自己的窗口，系统栏图标的深浅要另外跟着底色设置
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        val containerColor = MaterialTheme.colorScheme.surfaceContainer
        val lightContainer = containerColor.luminance() > 0.5f
        SideEffect {
            if (window != null) {
                WindowCompat.getInsetsController(window, window.decorView).apply {
                    isAppearanceLightStatusBars = lightContainer
                    isAppearanceLightNavigationBars = lightContainer
                }
            }
        }

        Surface(
            modifier = Modifier.fillMaxSize(),
            color = containerColor,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.displayCutout)),
            ) {
                val current = state
                CropTopBar(
                    state = current,
                    cropping = cropping || busy,
                    onClose = onDismiss,
                    onConfirm = { current?.let(::confirm) },
                )
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentAlignment = Alignment.Center,
                ) {
                    if (current != null) {
                        ImageCropper(
                            state = current,
                            refitSpec = MaterialTheme.motionScheme.defaultSpatialSpec(),
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else {
                        LoadingIndicator()
                    }
                }
                if (current != null && current.lockedRatio == null) {
                    CropAspectBar(state = current)
                }
            }
        }
    }
}

// 关闭、旋转、重置和确认
@Composable
private fun CropTopBar(
    state: ImageCropState?,
    cropping: Boolean,
    onClose: () -> Unit,
    onConfirm: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TextButton(onClick = onClose, enabled = !cropping) { Text("取消") }
        TextButton(onClick = { state?.rotate() }, enabled = state != null && !cropping) { Text("旋转") }
        TextButton(onClick = { state?.reset() }, enabled = state?.modified == true && !cropping) { Text("重置") }
        Spacer(Modifier.weight(1f))
        TextButton(onClick = onConfirm, enabled = state != null && !cropping) { Text("确认") }
    }
}

// 比例切换使用当前主题的紧凑 Chip，不引入上游新图标版本或整页视觉改版。
@Composable
private fun CropAspectBar(state: ImageCropState) {
    Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
            .padding(horizontal = 12.dp, vertical = 8.dp).selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        CropAspect.Options.forEach { aspect ->
            FilterChip(
                selected = state.aspect == aspect,
                onClick = { state.selectAspect(aspect) },
                label = {
                    Text(when (aspect) {
                        CropAspect.Free -> stringResource(R.string.image_crop_free)
                        CropAspect.Original -> stringResource(R.string.image_crop_original)
                        is CropAspect.Ratio -> "${aspect.width}:${aspect.height}"
                    })
                },
            )
        }
    }
}
