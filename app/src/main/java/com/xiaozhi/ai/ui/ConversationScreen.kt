package com.xiaozhi.ai.ui

import android.app.Activity
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.ui.layout.ContentScale
import androidx.compose.foundation.LocalOverscrollConfiguration
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import com.google.accompanist.permissions.ExperimentalPermissionsApi
import com.google.accompanist.permissions.rememberMultiplePermissionsState
import com.xiaozhi.ai.data.Message
import com.xiaozhi.ai.data.MessageRole
import com.xiaozhi.ai.viewmodel.ConversationState
import com.xiaozhi.ai.viewmodel.ConversationViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private val AuraBgTop = Color(0xFFF8F9FF)
private val AuraBgBottom = Color(0xFFFBF5FF)
private val AuraPrimary = Color(0xFF674BB5)
private val AuraSecondary = Color(0xFF64A8FE)
private val AuraTertiary = Color(0xFFF170B4)
private val AuraText = Color(0xFF121C2A)
private val AuraSubText = Color(0xFF6E6A78)

@OptIn(ExperimentalPermissionsApi::class)
@Composable
fun ConversationScreen(
    onNavigateToSettings: () -> Unit,
    viewModel: ConversationViewModel = viewModel()
) {
    val context = LocalContext.current

    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as Activity).window
            // 与 themes.xml 保持一致的浅色系统栏，不设透明（透明会露出黑色窗口对比层）
            window.statusBarColor = Color(0xFFF8F9FF).toArgb()
            window.navigationBarColor = Color(0xFFF8F9FF).toArgb()
            val controller = WindowCompat.getInsetsController(window, view)
            controller.isAppearanceLightStatusBars = true
            controller.isAppearanceLightNavigationBars = true
        }
    }

    val permissionsState = rememberMultiplePermissionsState(
        permissions = listOf(
            android.Manifest.permission.RECORD_AUDIO,
            android.Manifest.permission.MODIFY_AUDIO_SETTINGS,
            android.Manifest.permission.CALL_PHONE
        )
    )

    val state by viewModel.state.collectAsState()
    val isConnected by viewModel.isConnected.collectAsState()
    val errorMessage by viewModel.errorMessage.collectAsState()
    val showActivationDialog by viewModel.showActivationDialog.collectAsState()
    val activationCode by viewModel.activationCode.collectAsState()
    val showSubtitles by viewModel.showSubtitles.collectAsState()
    val messages by viewModel.messages.collectAsState()

    LaunchedEffect(permissionsState.allPermissionsGranted) {
        if (permissionsState.allPermissionsGranted) {
            viewModel.initializeAudio()
        } else {
            permissionsState.launchMultiplePermissionRequest()
        }
    }

    MainConversationContent(
        state = state,
        isConnected = isConnected,
        messages = messages,
        hasPermissions = permissionsState.allPermissionsGranted,
        onRequestPermissions = { permissionsState.launchMultiplePermissionRequest() },
        onShowSettings = onNavigateToSettings,
        showActivationDialog = showActivationDialog,
        activationCode = activationCode,
        showSubtitles = showSubtitles,
        onToggleSubtitles = { viewModel.toggleSubtitles() },
        errorMessage = errorMessage,
        viewModel = viewModel
    )
}

@OptIn(ExperimentalPermissionsApi::class)
@Composable
private fun MainConversationContent(
    state: ConversationState,
    isConnected: Boolean,
    messages: List<Message>,
    hasPermissions: Boolean,
    onRequestPermissions: () -> Unit,
    onShowSettings: () -> Unit,
    showActivationDialog: Boolean,
    activationCode: String?,
    showSubtitles: Boolean,
    onToggleSubtitles: () -> Unit,
    errorMessage: String?,
    viewModel: ConversationViewModel
) {
    var showPhoneControl by remember { mutableStateOf(false) }
    var showMotion by remember { mutableStateOf(false) }
    val autoMode by viewModel.autoMode.collectAsState()
    val standby by viewModel.standby.collectAsState()

    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .navigationBarsPadding(),
        contentWindowInsets = WindowInsets.ime,
        containerColor = AuraBgTop,
        topBar = {
            TopBar(
                showSubtitles = showSubtitles,
                onShowSettings = onShowSettings,
                onShowPhoneControl = { showPhoneControl = true },
                onShowMotion = { showMotion = true },
                onToggleSubtitles = onToggleSubtitles
            )
        }
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            // 像素兜底层：整屏铺一张浅色 PNG（ContentScale.Crop 不裁留白）。
            // 各 ROM 的「强制深色」会反转 Compose/ColorDrawable 画的纯色，但不会反转
            // Bitmap，所以无论系统怎么反色，屏幕每一寸都由这张浅色图覆盖，
            // 视频白色矩形周围不可能再出现黑框。
            Image(
                painter = painterResource(id = com.xiaozhi.ai.R.drawable.bg_gradient),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
             AuroraDecor()

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Top
            ) {
                if (showSubtitles) {
                    MessageList(
                        messages = messages,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                    )
                } else {
                    Spacer(modifier = Modifier.height(60.dp))
                    CenterPanel(state = state, isConnected = isConnected, viewModel = viewModel, onShowSettings = onShowSettings)
                    Spacer(modifier = Modifier.weight(1f))
                }
                
                ThreeButtonBar(
                    isConnected = isConnected,
                    autoMode = autoMode,
                    standby = standby,
                    onStart = {
                        if (hasPermissions) {
                            viewModel.startCall()
                        } else {
                            onRequestPermissions()
                        }
                    },
                    onStandby = { viewModel.enterStandby() },
                    onHangup = { viewModel.fullHangup() }
                )
            }

            if (!errorMessage.isNullOrBlank()) {
                Text(
                    text = errorMessage,
                    color = Color(0xFFBA1A1A),
                    fontSize = 12.sp,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 132.dp, start = 24.dp, end = 24.dp),
                    textAlign = TextAlign.Center
                )
            }
        }
    }

    if (showActivationDialog && activationCode != null) {
        AlertDialog(
            onDismissRequest = {},
            title = {
                Text(
                    text = "设备激活",
                    color = AuraText,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Column {
                    Text(text = "激活码：", color = AuraSubText)
                    Spacer(modifier = Modifier.height(8.dp))
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        color = Color(0xFFF3EEFF)
                    ) {
                        Text(
                            text = activationCode,
                            modifier = Modifier.padding(16.dp),
                            color = AuraPrimary,
                            textAlign = TextAlign.Center,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = { viewModel.onActivationConfirmed() },
                    colors = ButtonDefaults.buttonColors(containerColor = AuraPrimary)
                ) {
                    Text("我已激活", color = Color.White)
                }
            },
            containerColor = Color(0xFFFDFBFF)
        )
    }

    if (showPhoneControl) {
        PhoneControlDialog(viewModel = viewModel) { showPhoneControl = false }
    }
    if (showMotion) {
        MotionDialog(viewModel = viewModel) { showMotion = false }
    }
}

@Composable
private fun TopBar(
    showSubtitles: Boolean,
    onShowSettings: () -> Unit,
    onShowPhoneControl: () -> Unit,
    onShowMotion: () -> Unit,
    onToggleSubtitles: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(horizontal = 20.dp, vertical = 12.dp)
    ) {
        Box(
            modifier = Modifier
                .align(Alignment.CenterStart)
                .clickable(onClick = onShowSettings)
                .padding(8.dp)
        ) {
            Icon(
                imageVector = Icons.Outlined.Settings,
                contentDescription = "设置",
                tint = AuraPrimary,
                modifier = Modifier.size(24.dp)
            )
        }

        Box(
            modifier = Modifier
                .align(Alignment.CenterStart)
                .padding(start = 104.dp)
                .clickable(onClick = onShowMotion)
                .padding(8.dp)
        ) {
            Icon(
                imageVector = Icons.Outlined.PlayArrow,
                contentDescription = "形象动画",
                tint = AuraPrimary,
                modifier = Modifier.size(24.dp)
            )
        }

        Box(
            modifier = Modifier
                .align(Alignment.CenterStart)
                .padding(start = 52.dp)
                .clickable(onClick = onShowPhoneControl)
                .padding(8.dp)
        ) {
            Icon(
                imageVector = Icons.Outlined.Apps,
                contentDescription = "手机控制",
                tint = AuraPrimary,
                modifier = Modifier.size(24.dp)
            )
        }

        Text(
            text = "xiaozhi ${com.xiaozhi.ai.BuildConfig.VERSION_TAG}",
            color = AuraPrimary,
            style = TextStyle(fontSize = 18.sp, fontWeight = FontWeight.Bold),
            modifier = Modifier.align(Alignment.Center)
        )

        Box(
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .clickable(onClick = onToggleSubtitles)
                .padding(8.dp)
        ) {
            Icon(
                painter = painterResource(
                    id = if (showSubtitles) com.xiaozhi.ai.R.drawable.subtitle_on else com.xiaozhi.ai.R.drawable.subtitle_off
                ),
                contentDescription = "字幕",
                tint = if (showSubtitles) AuraPrimary else AuraSubText,
                modifier = Modifier.size(24.dp)
            )
        }
    }
}

@Composable
private fun AuroraDecor() {
    Box(modifier = Modifier.fillMaxSize()) {
        Box(
            modifier = Modifier
                .size(420.dp)
                .align(Alignment.TopCenter)
                .background(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            AuraPrimary.copy(alpha = 0.16f),
                            AuraSecondary.copy(alpha = 0.10f),
                            Color.Transparent
                        )
                    ),
                    shape = CircleShape
                )
        )

        Box(
            modifier = Modifier
                .size(540.dp)
                .align(Alignment.Center)
                .background(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            AuraPrimary.copy(alpha = 0.14f),
                            AuraTertiary.copy(alpha = 0.09f),
                            Color.Transparent
                        )
                    ),
                    shape = CircleShape
                )
        )
    }
}

@Composable
private fun CenterPanel(
    state: ConversationState,
    isConnected: Boolean,
    viewModel: ConversationViewModel,
    onShowSettings: () -> Unit
) {
    val autoMode by viewModel.autoMode.collectAsState()
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        AnimatedPortrait(
            state = state,
            isConnected = isConnected,
            viewModel = viewModel,
            modifier = Modifier
                .fillMaxWidth()
        )

        Spacer(modifier = Modifier.height(20.dp))
        // 原来是一行 26sp 文字却要点击，命中区太小；改成 56dp 高的大按钮
        Button(
            onClick = {
                if (!isConnected) {
                    onShowSettings()
                } else if (state == ConversationState.LISTENING) {
                    viewModel.stopListening()
                } else if (autoMode) {
                    viewModel.hangUp("button_hangup")
                } else if (state == ConversationState.IDLE) {
                    viewModel.startAutoConversation()
                }
            },
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp)
                .height(56.dp),
            shape = RoundedCornerShape(18.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = AuraPrimary, contentColor = Color.White),
            elevation = ButtonDefaults.buttonElevation(defaultElevation = 6.dp)
        ) {
            Text(
                text = buttonTitle(state, isConnected, autoMode),
                style = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.Bold)
            )
        }
    }
}

private fun buttonTitle(state: ConversationState, isConnected: Boolean, autoMode: Boolean): String {
    if (!isConnected) return "点此设置并连接"
    if (autoMode) return "连续对话中 · 点此挂断"
    return when (state) {
        ConversationState.CONNECTING -> "连接中..."
        ConversationState.LISTENING -> "正在倾听 · 点此结束"
        ConversationState.PROCESSING -> "正在思考..."
        ConversationState.SPEAKING -> "正在回答 · 点此打断"
        ConversationState.IDLE -> "开始对话"
    }
}

private fun stateTitle(state: ConversationState, isConnected: Boolean): String {
    if (!isConnected) {
        return if (state == ConversationState.CONNECTING) "连接中..." else "点击后开始对话"
    }
    return when (state) {
        ConversationState.CONNECTING -> "连接中..."
        ConversationState.LISTENING -> "正在倾听..."
        ConversationState.PROCESSING -> "正在思考..."
        ConversationState.SPEAKING -> "正在回答..."
        ConversationState.IDLE -> "准备就绪"
    }
}

private fun stateSubtitle(state: ConversationState, isConnected: Boolean): String {
    if (!isConnected) {
        return if (state == ConversationState.CONNECTING) "正在建立连接" else ""
    }
    return when (state) {
        ConversationState.CONNECTING -> "正在建立连接"
        ConversationState.LISTENING -> "正在为您服务"
        ConversationState.PROCESSING -> "正在生成回复"
        ConversationState.SPEAKING -> "正在回复您"
        ConversationState.IDLE -> ""
    }
}

@Composable
private fun SmallGlassAction(
    icon: @Composable () -> Unit,
    enablePulse: Boolean = false,
    onClick: () -> Unit,
    contentOverlay: @Composable (() -> Unit)? = null
) {
    Surface(
        modifier = Modifier.size(56.dp),
        shape = CircleShape,
        color = if (enablePulse) Color(0x40FFFFFF) else Color(0x2AFFFFFF),
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.65f))
    ) {
        Box(contentAlignment = Alignment.Center) {
            IconButton(onClick = onClick, modifier = Modifier.fillMaxSize()) {
                icon()
            }
            contentOverlay?.invoke()
        }
    }
}

@Composable
private fun HoldToTalkOverlay(
    isConnected: Boolean,
    hasPermissions: Boolean,
    viewModel: ConversationViewModel
) {
    val coroutineScope = rememberCoroutineScope()
    var pressed by remember { mutableStateOf(false) }
    var longPressJob by remember { mutableStateOf<Job?>(null) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(isConnected, hasPermissions) {
                awaitEachGesture {
                    awaitFirstDown()
                    if (!isConnected || !hasPermissions) {
                        return@awaitEachGesture
                    }

                    pressed = true
                    var started = false
                    longPressJob = coroutineScope.launch {
                        delay(180)
                        if (pressed) {
                            viewModel.startListening()
                            started = true
                        }
                    }

                    do {
                        val event = awaitPointerEvent()
                    } while (event.changes.any { it.pressed })

                    pressed = false
                    longPressJob?.cancel()
                    if (started) {
                        viewModel.stopListening()
                    }
                }
            }
    )
}

@Composable
private fun ThreeButtonBar(
    isConnected: Boolean,
    autoMode: Boolean,
    standby: Boolean,
    onStart: () -> Unit,
    onStandby: () -> Unit,
    onHangup: () -> Unit
) {
    val status = when {
        standby -> "待机 · 语音唤醒中（说句话自动开始）"
        autoMode -> "连续对话中 · 说「挂断」或点待机"
        isConnected -> "已连接 · 待机中"
        else -> "未连接 · 点「开始」连接"
    }
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(status, fontSize = 12.sp, color = Color(0xFF9A8FC0),
            modifier = Modifier.padding(bottom = 8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Button(
                onClick = onStart,
                modifier = Modifier.weight(1f).height(52.dp),
                shape = RoundedCornerShape(16.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF4CAF50))
            ) { Text("开始", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold) }

            OutlinedButton(
                onClick = onStandby,
                modifier = Modifier.weight(1f).height(52.dp),
                shape = RoundedCornerShape(16.dp)
            ) { Text("待机", color = AuraPrimary, fontSize = 16.sp, fontWeight = FontWeight.Bold) }

            Button(
                onClick = onHangup,
                modifier = Modifier.weight(1f).height(52.dp),
                shape = RoundedCornerShape(16.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFBD1620))
            ) { Text("挂断", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold) }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MessageList(
    messages: List<Message>,
    modifier: Modifier = Modifier
) {
    val listState = rememberLazyListState()

    // 自动滚动到底部：当消息数量变化或最后一条消息内容变化时触发
    val lastMessageContent = messages.lastOrNull()?.content
    LaunchedEffect(messages.size, lastMessageContent) {
        if (messages.isNotEmpty()) {
            listState.animateScrollToItem(messages.size - 1)
        }
    }

    CompositionLocalProvider(
        LocalOverscrollConfiguration provides null
    ) {
        LazyColumn(
            state = listState,
            modifier = modifier,
            contentPadding = PaddingValues(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            items(messages) { message ->
                ChatBubble(message = message)
            }
        }
    }
}

@Composable
private fun ChatBubble(message: Message) {
    val isUser = message.role == MessageRole.USER
    val alignment = if (isUser) Alignment.End else Alignment.Start
    val backgroundColor = if (isUser) AuraPrimary else Color.White
    val contentColor = if (isUser) Color.White else AuraText
    val shape = if (isUser) {
        RoundedCornerShape(20.dp, 4.dp, 20.dp, 20.dp)
    } else {
        RoundedCornerShape(4.dp, 20.dp, 20.dp, 20.dp)
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = alignment
    ) {
        Surface(
            color = backgroundColor,
            shape = shape,
            shadowElevation = 2.dp,
            modifier = Modifier.widthIn(max = 280.dp)
        ) {
            Text(
                text = message.content,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                color = contentColor,
                fontSize = 15.sp,
                lineHeight = 22.sp
            )
        }
    }
}
