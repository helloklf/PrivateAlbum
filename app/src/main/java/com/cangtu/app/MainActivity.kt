package com.cangtu.app

import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalConfiguration
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import com.cangtu.app.ui.AlbumScreen
import com.cangtu.app.ui.AlbumViewModel
import com.cangtu.app.ui.PermissionGate
import com.cangtu.app.ui.theme.CangTuTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 隐私防窥：切成后台时不在最近任务里显示应用画面预览。
        // Android 13+ 只需关闭最近任务缩略图（App 内仍可正常截图）；Android 12 及以下没有该接口，退化为 FLAG_SECURE。
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            setRecentsScreenshotEnabled(false)
        } else {
            window.setFlags(
                WindowManager.LayoutParams.FLAG_SECURE,
                WindowManager.LayoutParams.FLAG_SECURE,
            )
        }
        enableEdgeToEdge()
        setContent {
            CangTuTheme {
                // 横屏时自动隐藏状态栏（从顶部下滑可临时呼出），竖屏恢复显示
                val configuration = LocalConfiguration.current
                val isLandscape = configuration.screenWidthDp > configuration.screenHeightDp
                DisposableEffect(isLandscape) {
                    val controller = WindowCompat.getInsetsController(window, window.decorView)
                    if (isLandscape) {
                        controller.systemBarsBehavior =
                            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                        controller.hide(WindowInsetsCompat.Type.statusBars())
                    } else {
                        controller.show(WindowInsetsCompat.Type.statusBars())
                    }
                    onDispose { }
                }
                val vm: AlbumViewModel = viewModel(factory = AlbumViewModel.Factory)
                PermissionGate(vm) {
                    AlbumScreen(vm)
                }
            }
        }
    }
}
