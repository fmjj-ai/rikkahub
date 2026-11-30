package me.rerere.rikkahub.ui.hooks

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 创建一个节流函数包装器
 *
 * @param intervalMillis 间隔时间（毫秒）
 * @param function 要执行的函数
 * @return 包装后的节流函数
 */
@Composable
fun <T> useThrottle(
    intervalMillis: Long = 300,
    function: (T) -> Unit
): (T) -> Unit {
    val scope = rememberCoroutineScope()
    val latestFunction by rememberUpdatedState(function)
    val isThrottling = remember { AtomicBoolean(false) }
    val hasPending = remember { AtomicBoolean(false) }
    val latestParam = remember { mutableStateOf<T?>(null) }

    return remember(scope, intervalMillis) {
        { param: T ->
            if (!isThrottling.getAndSet(true)) {
                latestFunction(param)

                scope.launch {
                    delay(intervalMillis)
                    isThrottling.set(false)

                    // 仅当冷却期内收到新的参数调用时，才在冷却结束后补执行一次
                    if (hasPending.getAndSet(false)) {
                        val pendingValue = latestParam.value
                        latestParam.value = null
                        @Suppress("UNCHECKED_CAST")
                        latestFunction(pendingValue as T)
                    }
                }
            } else {
                latestParam.value = param
                hasPending.set(true)
            }
        }
    }
}
