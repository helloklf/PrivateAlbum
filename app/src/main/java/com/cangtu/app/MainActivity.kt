package com.cangtu.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.viewmodel.compose.viewModel
import com.cangtu.app.ui.AlbumScreen
import com.cangtu.app.ui.AlbumViewModel
import com.cangtu.app.ui.theme.CangTuTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            CangTuTheme {
                val vm: AlbumViewModel = viewModel(factory = AlbumViewModel.Factory)
                AlbumScreen(vm)
            }
        }
    }
}
