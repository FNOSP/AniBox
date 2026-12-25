package com.anibox.mobile.app

import android.util.Log
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * 受控应用级后台协程作用域：
 * 替代各页面中零散的裸 `CoroutineScope(Dispatchers.IO).launch`，
 * 统一挂载 SupervisorJob 与异常兜底日志，防止后台退场/预热任务静默泄漏或崩溃。
 */
object AppBackgroundScope {
    private const val TAG = "AniBoxBgScope"

    private val exceptionHandler = CoroutineExceptionHandler { _, throwable ->
        Log.w(TAG, "background task failed: ${throwable.message}", throwable)
    }

    val ioScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO + exceptionHandler)

    fun launchIo(block: suspend CoroutineScope.() -> Unit) = ioScope.launch(block = block)
}
