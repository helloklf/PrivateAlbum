package com.cangtu.app

import android.os.Bundle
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
