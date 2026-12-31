package com.xiaozhi.ai

import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.xiaozhi.ai.data.ConfigManager
import com.xiaozhi.ai.ui.ConversationScreen
import com.xiaozhi.ai.ui.SettingsScreen
import com.xiaozhi.ai.ui.theme.DarkColorScheme
import com.xiaozhi.ai.ui.theme.YTheme
import com.xiaozhi.ai.viewmodel.ConversationViewModel

sealed class Screen(val route: String) {
    object Conversation : Screen("conversation")
    object Settings : Screen("settings")
}

class MainActivity : ComponentActivity() {
    companion object {
        private const val TAG = "MainActivity"
    }
    
    /**
     * 从 View 级别彻底关掉各 ROM 的「强制深色 / 深色反转」。
     * 只在 themes.xml 写 forceDarkAllowed=false 不够：部分厂商的深色引擎作用在
     * decorView / Compose 的 AndroidComposeView 这一层，会把 Compose 画的浅色
     * 渐变反转成黑底，而视频帧是 Bitmap 不受反转 → 就成了"白矩形 + 黑框"。
     */
    private fun forceLightWindow() {
        window.setBackgroundDrawable(ColorDrawable(Color.rgb(248, 249, 255)))
        window.statusBarColor = Color.rgb(248, 249, 255)
        window.navigationBarColor = Color.rgb(248, 249, 255)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            fun disable(v: android.view.View) {
                v.setForceDarkAllowed(false)
                if (v is android.view.ViewGroup) {
                    for (i in 0 until v.childCount) disable(v.getChildAt(i))
                }
            }
            disable(window.decorView)
            window.decorView.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
                // Compose 的 AndroidComposeView 是后加进来的，布局变化时再压一遍
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) disable(v)
            }
            window.decorView.viewTreeObserver.addOnGlobalLayoutListener {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) disable(window.decorView)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 不再启用 edge-to-edge：它会让内容画到系统栏后面并把系统栏设成透明，
        // 部分 ROM 会在上下露出窗口底色/黑色对比层，形成残留的"黑框"。
        // 系统栏颜色统一由 themes.xml / values-night 固定为浅色。
        forceLightWindow()
        
        Log.d(TAG, "应用启动，开始初始化...")
        
        setContent {
            // 关闭 Android 12+ 的 Monet 动态取色：
            // 它会把窗口背景算成纯黑，不透明白底视频四周就会露出一圈"黑边框"。
            // 固定使用工程自带的浅色配色，与视频白底/浅灰底一致。
            YTheme(
                darkTheme = true,
                dynamicColor = false
            ) {
                val context = LocalContext.current
                val configManager = remember { ConfigManager(context) }
                val navController = rememberNavController()
                
                // 获取当前配置
                val currentConfig = configManager.loadConfig()
                
                // 决定初始页面：如果未配置 OTA 或 WSS，跳转到设置页面
                val startDestination = if (currentConfig.otaUrl.isBlank() && currentConfig.websocketUrl.isBlank()) {
                    Screen.Settings.route
                } else {
                    Screen.Conversation.route
                }

                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = DarkColorScheme.background
                ) {
                    val conversationViewModel: ConversationViewModel = viewModel()
                    val activity = context as? ComponentActivity

                    // 语音说出「退出应用/退出小智」时真正退出 App
                    LaunchedEffect(Unit) {
                        conversationViewModel.exitApp.collect {
                            activity?.finish()
                        }
                    }
                    
                    NavHost(
                        navController = navController,
                        startDestination = startDestination
                    ) {
                        composable(Screen.Conversation.route) {
                            ConversationScreen(
                                onNavigateToSettings = {
                                    navController.navigate(Screen.Settings.route)
                                },
                                viewModel = conversationViewModel
                            )
                        }
                        
                        composable(Screen.Settings.route) {
                            var editedConfig by remember { mutableStateOf(configManager.loadConfig()) }
                            SettingsScreen(
                                config = editedConfig,
                                onConfigChange = { newConfig ->
                                    configManager.saveConfig(newConfig)
                                    editedConfig = newConfig
                                    conversationViewModel.updateConfig(newConfig)
                                    
                                    // 如果配置已完成，返回或跳转到对话页面
                                    if (newConfig.otaUrl.isNotBlank() || newConfig.websocketUrl.isNotBlank()) {
                                        if (navController.previousBackStackEntry != null) {
                                            navController.popBackStack()
                                        } else {
                                            navController.navigate(Screen.Conversation.route) {
                                                popUpTo(Screen.Settings.route) { inclusive = true }
                                            }
                                        }
                                    }
                                },
                                onBack = {
                                    val config = configManager.loadConfig()
                                    if (config.otaUrl.isNotBlank() || config.websocketUrl.isNotBlank()) {
                                        if (navController.previousBackStackEntry != null) {
                                            navController.popBackStack()
                                        } else {
                                            navController.navigate(Screen.Conversation.route) {
                                                popUpTo(Screen.Settings.route) { inclusive = true }
                                            }
                                        }
                                    }
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}