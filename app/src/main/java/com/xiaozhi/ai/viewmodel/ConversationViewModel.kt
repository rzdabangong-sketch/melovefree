package com.xiaozhi.ai.viewmodel

import android.annotation.SuppressLint
import android.app.Application
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.google.gson.Gson
import com.google.gson.JsonObject
import com.xiaozhi.ai.audio.AudioEvent
import com.xiaozhi.ai.audio.EnhancedAudioManager
import com.xiaozhi.ai.data.ConfigManager
import com.xiaozhi.ai.data.Message
import com.xiaozhi.ai.data.MessageRole
import com.xiaozhi.ai.data.XiaozhiConfig
import com.xiaozhi.ai.network.WebSocketEvent
import com.xiaozhi.ai.network.WebSocketManager
import com.xiaozhi.ai.network.OtaService
import com.xiaozhi.ai.control.McpHandler
import com.xiaozhi.ai.control.PhoneController
import com.xiaozhi.ai.control.VoiceVolumeParser
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

/**
 * 对话状态
 */
enum class ConversationState {
    IDLE,           // 空闲
    CONNECTING,     // 连接中
    LISTENING,      // 聆听中
    PROCESSING,     // 处理中
    SPEAKING        // 说话中
}

/**
 * 对话ViewModel
 */
class ConversationViewModel(application: Application) : AndroidViewModel(application) {
    companion object {
        private const val TAG = "ConversationViewModel"
    }

    private val gson = Gson()
    private val webSocketManager = WebSocketManager(application)
    private val audioManager = EnhancedAudioManager(application)
    private val otaService = OtaService()
    private val phoneController = PhoneController(application)
    private val mcpHandler = McpHandler(
        controller = phoneController,
        send = { msg -> webSocketManager.sendTextMessage(msg) },
        onEvent = { note ->
            Log.d(TAG, "手机控制: $note")
            addMessage(Message(role = MessageRole.SYSTEM, content = "手机控制: $note"))
        },
        // 本地已按语音指令调过音量时，短时间忽略服务端重复下发的 MCP 音量调用，
        // 避免「调大一点」被本地 +20 一次、服务端再 +20 一次
        suppressVolume = { suppressRemoteVolume() }
    )

    // 状态管理
    private val _state = MutableStateFlow(ConversationState.IDLE)
    val state: StateFlow<ConversationState> = _state.asStateFlow()

    private val _isConnected = MutableStateFlow(false)
    val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

    private val _messages = MutableStateFlow<List<Message>>(emptyList())
    val messages: StateFlow<List<Message>> = _messages.asStateFlow()

    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage.asStateFlow()
    
    // 激活弹窗状态
    private val _showActivationDialog = MutableStateFlow(false)
    val showActivationDialog: StateFlow<Boolean> = _showActivationDialog.asStateFlow()
    
    private val _activationCode = MutableStateFlow<String?>(null)
    val activationCode: StateFlow<String?> = _activationCode.asStateFlow()

    // 字幕显示状态
    private val _showSubtitles = MutableStateFlow(false)
    val showSubtitles: StateFlow<Boolean> = _showSubtitles.asStateFlow()

    // 配置管理
    private val configManager = ConfigManager(application)
    private var config = configManager.loadConfig()
    
    // 多轮对话支持（StateFlow 供 UI 观察）
    private val _isAutoMode = MutableStateFlow(false)
    val autoMode: StateFlow<Boolean> = _isAutoMode.asStateFlow()

    // 待机状态（挂断对话但保持连接，并开启低耗语音唤醒监听）
    private val _standby = MutableStateFlow(false)
    val standby: StateFlow<Boolean> = _standby.asStateFlow()

    // 自定义动画素材版本（导入 GIF/WebP/MP4 后 +1，触发形象层重载）
    private val _motionVersion = MutableStateFlow(0)
    val motionVersion: StateFlow<Int> = _motionVersion.asStateFlow()

    // 服务端 llm 情绪（供形象表情互动使用）
    private val _emotion = MutableStateFlow("")
    val emotion: StateFlow<String> = _emotion.asStateFlow()

    // 语音「退出应用」指令 → 通知 Activity finish
    private val _exitApp = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val exitApp: SharedFlow<Unit> = _exitApp.asSharedFlow()

    // 语音挂断后屏蔽服务端迟到的 TTS，直到用户重新发起一轮
    private var commandHangup = false

    // 本地语音音量指令执行时刻，用于抑制服务端重复调用（4 秒窗口）
    private var lastLocalVolumeAt = 0L
    private fun suppressRemoteVolume(): Boolean =
        lastLocalVolumeAt > 0 && System.currentTimeMillis() - lastLocalVolumeAt < 4000L
    private var currentUserMessage: String? = null

    // 音频初始化状态
    private var isAudioInitialized = false

    init {
        // 仅启动事件监听
        startEventListening()
    }

    /**
     * 初始化音频服务（在获得权限后调用）
     */
    @SuppressLint("MissingPermission")
    fun initializeAudio() {
        if (isAudioInitialized) return
        
        // 初始化音频管理器
        if (!audioManager.initialize()) {
            _errorMessage.value = "音频系统初始化失败"
        } else {
            isAudioInitialized = true
            _errorMessage.value = null // 清除可能存在的错误信息
            Log.d(TAG, "音频系统初始化成功")
        }
    }
    
    /**
     * 启动事件监听
     */
    private fun startEventListening() {
        // 监听WebSocket事件 - 确保在WebSocket连接之前就开始监听
        viewModelScope.launch {
            Log.d(TAG, "开始监听WebSocket事件")
            webSocketManager.events.collect { event ->
                handleWebSocketEvent(event)
            }
        }

        // 监听音频事件
        viewModelScope.launch {
            audioManager.audioEvents.collect { event ->
                handleAudioEvent(event)
            }
        }
    }

    /**
     * 执行OTA检查并连接服务器
     */
    private fun performOtaCheck() {
        _state.value = ConversationState.CONNECTING
        viewModelScope.launch {
            try {
                // 检查OTA URL是否配置
                if (config.otaUrl.isBlank()) {
                    Log.w(TAG, "OTA URL未配置，跳过OTA检查直接连接")
                    connectToServer()
                    return@launch
                }
                
                Log.d(TAG, "开始执行OTA检查...")
                val result = otaService.reportDeviceAndGetOta(
                    clientId = config.uuid,
                    deviceId = config.macAddress,
                    otaUrl = config.otaUrl
                )
                
                result.onSuccess { otaResponse ->
                    Log.d(TAG, "OTA检查成功")
                    Log.d(TAG, "服务器时间: ${otaResponse.serverTime.timestamp}")
                    Log.d(TAG, "固件版本: ${otaResponse.firmware.version}")
                    Log.d(TAG, "WebSocket URL: ${otaResponse.websocket.url}")
                    
                    // 更新WebSocket URL（如果服务器返回了新的URL）
                    updateWebSocketUrl(otaResponse.websocket.url)
                    
                    // 处理激活信息（如果是首次激活）
                    otaResponse.activation?.let { activation ->
                        Log.d(TAG, "设备激活信息: ${activation.message}")
                        Log.d(TAG, "激活码: ${activation.code}")
                        // 设备未激活，显示激活弹窗
                        _activationCode.value = activation.code
                        _showActivationDialog.value = true
                        _state.value = ConversationState.IDLE
                        return@onSuccess // 不连接WebSocket，等待用户确认激活
                    }
                    
                    // OTA检查完成后连接WebSocket（仅在没有activation时）
                    connectToServer()
                }.onFailure { exception ->
                    Log.e(TAG, "OTA检查失败，尝试直接连接", exception)
                    _errorMessage.value = "OTA检查失败: ${exception.message}"
                    connectToServer()
                }
            } catch (e: Exception) {
                Log.e(TAG, "OTA检查异常，尝试直接连接", e)
                _errorMessage.value = "OTA检查异常: ${e.message}"
                connectToServer()
            }
        }
    }
    
    /**
     * 用户确认激活后连接WebSocket
     */
    fun onActivationConfirmed() {
        Log.d(TAG, "用户确认激活，开始连接WebSocket")
        _showActivationDialog.value = false
        _activationCode.value = null
        connectToServer()
    }
    
    /**
     * 关闭激活弹窗
     */
    fun dismissActivationDialog() {
        _showActivationDialog.value = false
        _activationCode.value = null
    }
    
    /**
     * 更新WebSocket URL
     */
    private fun updateWebSocketUrl(newUrl: String) {
        if (newUrl.isNotEmpty() && newUrl != config.websocketUrl) {
            Log.d(TAG, "更新WebSocket URL: $newUrl")
            // 更新配置中的WebSocket URL
            val updatedConfig = config.copy(websocketUrl = newUrl)
            updateConfig(updatedConfig)
        }
    }

    /**
     * 连接到服务器
     */
    fun connect() {
        performOtaCheck()
    }

    /**
     * 连接到服务器
     */
    private fun connectToServer() {
        _state.value = ConversationState.CONNECTING
        
        // 如果websocketUrl为空，先请求OTA接口获取websocketUrl
        if (config.websocketUrl.isBlank()) {
            Log.d(TAG, "WebSocket URL为空，先执行OTA检查获取URL")
            performOtaCheckForWebSocketUrl()
        } else {
            // 直接使用配置的websocketUrl连接
            Log.d(TAG, "使用配置的WebSocket URL连接: ${config.websocketUrl}")
            webSocketManager.connect(
                url = config.websocketUrl,
                deviceId = config.macAddress,
                token = config.token
            )
        }
    }
    
    /**
     * 专门用于获取WebSocket URL的OTA检查
     */
    private fun performOtaCheckForWebSocketUrl() {
        viewModelScope.launch {
            try {
                // 检查OTA URL是否配置
                if (config.otaUrl.isBlank()) {
                    Log.w(TAG, "OTA URL未配置，无法获取WebSocket URL")
                    _errorMessage.value = "OTA URL未配置，无法连接服务器"
                    _state.value = ConversationState.IDLE
                    return@launch
                }
                
                Log.d(TAG, "执行OTA检查以获取WebSocket URL...")
                val result = otaService.reportDeviceAndGetOta(
                    clientId = config.uuid,
                    deviceId = config.macAddress,
                    otaUrl = config.otaUrl
                )
                
                result.onSuccess { otaResponse ->
                    Log.d(TAG, "获取WebSocket URL成功: ${otaResponse.websocket.url}")
                    
                    // 更新WebSocket URL
                    updateWebSocketUrl(otaResponse.websocket.url)
                    
                    // 处理激活信息（如果是首次激活）
                    otaResponse.activation?.let { activation ->
                        Log.d(TAG, "设备激活信息: ${activation.message}")
                        Log.d(TAG, "激活码: ${activation.code}")
                        // 设备未激活，显示激活弹窗
                        _activationCode.value = activation.code
                        _showActivationDialog.value = true
                        return@onSuccess // 不连接WebSocket，等待用户确认激活
                    }
                    
                    // 使用获取到的WebSocket URL连接（仅在没有activation时）
                    webSocketManager.connect(
                        url = otaResponse.websocket.url,
                        deviceId = config.macAddress,
                        token = config.token
                    )
                }.onFailure { exception ->
                    Log.e(TAG, "获取WebSocket URL失败", exception)
                    _errorMessage.value = "获取WebSocket URL失败: ${exception.message}"
                    _state.value = ConversationState.IDLE
                }
            } catch (e: Exception) {
                Log.e(TAG, "获取WebSocket URL异常", e)
                _errorMessage.value = "获取WebSocket URL异常: ${e.message}"
                _state.value = ConversationState.IDLE
            }
        }
    }
    
    /**
     * 更新配置
     */
    fun updateConfig(newConfig: XiaozhiConfig) {
        val oldConfig = config
        config = newConfig
        configManager.saveConfig(newConfig)
        Log.d(TAG, "配置已更新")
        
        // 如果WebSocket相关配置发生变化，仅断开当前连接，不自动重连
        if (oldConfig.websocketUrl != newConfig.websocketUrl || 
            oldConfig.macAddress != newConfig.macAddress ||
            oldConfig.token != newConfig.token) {
            Log.d(TAG, "WebSocket配置发生变化，断开当前连接，等待用户手动点击通话")
            disconnect()
        }
    }

    /**
     * 处理WebSocket事件
     */
    private fun handleWebSocketEvent(event: WebSocketEvent) {
        Log.d(TAG, "收到WebSocket事件: ${event::class.simpleName}")
        when (event) {
            is WebSocketEvent.HelloReceived -> {
                Log.d(TAG, "握手完成")
            }
            
            is WebSocketEvent.Connected -> {
                Log.d(TAG, "WebSocket连接成功")
                _isConnected.value = true
                _standby.value = false
                _state.value = ConversationState.IDLE
                _errorMessage.value = null
                
                // 上报旧版 IoT 描述符（MCP 由服务端主动 initialize/tools/list）
                webSocketManager.sendTextMessage(mcpHandler.iotDescriptors())
                // 连接成功后自动进入对话模式
                startAutoConversation()
            }

            is WebSocketEvent.Disconnected -> {
                Log.d(TAG, "WebSocket连接断开")
                _isConnected.value = false
                _state.value = ConversationState.IDLE
                audioManager.stopRecording()
                audioManager.stopPlaying()
            }

            is WebSocketEvent.TextMessage -> {
                handleTextMessage(event.message)
            }

            is WebSocketEvent.BinaryMessage -> {
                handleBinaryMessage(event.data)
            }
            
            is WebSocketEvent.MCPMessage -> {
                handleMCPMessage(event.message)
            }

            is WebSocketEvent.Error -> {
                Log.e(TAG, "WebSocket错误: ${event.error}")
                _errorMessage.value = event.error
                _state.value = ConversationState.IDLE
                audioManager.stopRecording()
                audioManager.stopPlaying()
            }
        }
    }

    /**
     * 处理文本消息
     */
    private fun handleTextMessage(message: String) {
        try {
            val json = gson.fromJson(message, JsonObject::class.java)
            val type = json.get("type")?.asString
            val sessionId = json.get("session_id")?.asString

            Log.d(TAG, "处理消息类型: $type, session_id: $sessionId")

            when (type) {
                "stt" -> {
                    // 语音转文本结果
                    val text = json.get("text")?.asString
                    if (!text.isNullOrEmpty() && !text.contains("请登录控制面板")) {
                        currentUserMessage = text
                        addMessage(Message(
                            role = MessageRole.USER,
                            content = text
                        ))
                        // STT结果表示用户说话结束，停止录音
                        audioManager.stopRecording()
                        // 本地语音指令优先处理（退出/挂断），不等服务端 LLM 编排
                        if (handleVoiceCommand(text)) return
                        _state.value = ConversationState.PROCESSING
                    }
                }
                
                "llm" -> {
                    // 大语言模型结果
                    val emotion = json.get("emotion")?.asString
                    val text = json.get("text")?.asString
                    Log.d(TAG, "收到表情: $emotion, 文本: $text")
                    if (!emotion.isNullOrEmpty()) _emotion.value = emotion
                    if (!text.isNullOrEmpty()) {
                        updateAssistantMessage(text)
                    }
                }
                
                "tts" -> {
                    val state = json.get("state")?.asString
                    // 语音挂断之后服务端可能仍推来这一轮的 TTS，直接吞掉，避免「挂不断」
                    if (commandHangup) {
                        audioManager.stopPlaying()
                        _state.value = ConversationState.IDLE
                        return
                    }
                    when (state) {
                        "sentence_start" -> {
                            // TTS句子开始，显示要播放的文本
                            val text = json.get("text")?.asString
                            if (!text.isNullOrEmpty()) {
                                updateAssistantMessage(text)
                            }
                        }
                        "sentence_end" -> {
                            // TTS句子结束，有时包含完整的句子内容
                            val text = json.get("text")?.asString
                            if (!text.isNullOrEmpty()) {
                                // 检查是否需要更新（如果sentence_start已经包含了这部分内容则跳过，或者直接替换为更完整的text）
                                // 这里简单处理：如果当前最后一条助手消息内容不包含这段text，则更新/追加
                                Log.d(TAG, "收到 sentence_end: $text")
                                // 注意：根据不同服务端的实现，sentence_end 可能包含整句，也可能只是最后一段
                                // 为了保险，这里我们信任 sentence_end 的完整性，如果它比当前存的长，就用它
                                syncAssistantMessage(text)
                            }
                        }
                        "start" -> {
                            // TTS开始播放
                            _state.value = ConversationState.SPEAKING
                            Log.d(TAG, "开始TTS播放")
                        }
                        "stop" -> {
                            // TTS播放结束
                            audioManager.stopPlaying()
                            Log.d(TAG, "TTS播放结束")
                            
                            _emotion.value = ""
                            // 根据模式决定下一步
                            if (_isAutoMode.value) {
                                // 自动模式：继续下一轮对话
                                startNextRound()
                            } else {
                                // 手动模式：回到空闲状态
                                _state.value = ConversationState.IDLE
                            }
                        }
                    }
                }

                else -> {
                    // 个别服务端直接发内层 JSON-RPC（无外层 type），别静默丢弃
                    if (json.has("method") || json.has("jsonrpc")) {
                        Log.d(TAG, "收到裸 JSON-RPC 控制消息，转交 MCP 处理器")
                        mcpHandler.handle(message)
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "解析文本消息失败", e)
        }
    }

    /**
     * 处理二进制消息（音频数据）
     */
    private fun handleBinaryMessage(data: ByteArray) {
        
        Log.d(TAG, "收到二进制消息，长度: ${data.size}")
        audioManager.playAudio(data)
    }

    /**
     * 处理音频事件
     */
    private fun handleAudioEvent(event: AudioEvent) {
        when (event) {
            is AudioEvent.AudioData -> {
                // 只有在聆听状态才发送音频数据
                if (_state.value == ConversationState.LISTENING) {
                    webSocketManager.sendBinaryMessage(event.data)
                }
            }
            is AudioEvent.Error -> {
                Log.e(TAG, "音频错误: ${event.message}")
                _errorMessage.value = event.message
                stopListening()
            }
        }
    }

    /**
     * 开始聆听（手动模式）
     */
    fun startListening() {
        if (_state.value != ConversationState.IDLE || !_isConnected.value) {
            return
        }

        _isAutoMode.value = false
        commandHangup = false
        _standby.value = false
        _state.value = ConversationState.LISTENING
        audioManager.startRecording()
        
        // 发送开始聆听消息
        webSocketManager.sendStartListening("manual")
        Log.d(TAG, "开始手动聆听")
    }

    /**
     * 开始自动对话模式
     */
    fun startAutoConversation() {
        if (_state.value != ConversationState.IDLE || !_isConnected.value) {
            return
        }

        _isAutoMode.value = true
        commandHangup = false
        _standby.value = false
        _state.value = ConversationState.LISTENING
        audioManager.startRecording()
        
        // 发送开始聆听消息
        webSocketManager.sendStartListening("auto")
        Log.d(TAG, "开始自动对话模式")
    }

    /**
     * 停止聆听
     */
    fun stopListening() {
        if (_state.value != ConversationState.LISTENING) {
            return
        }

        audioManager.stopRecording()
        _state.value = ConversationState.PROCESSING
        
        // 发送停止聆听消息
        webSocketManager.sendStopListening()
        Log.d(TAG, "停止聆听")
    }

    /**
     * 取消当前录音并发送中止信号（可选原因）
     * 用于上滑取消等场景：立即停止录音、停止Opus数据传输，并发送 type=abort 给服务器。
     */
    fun cancelListeningWithAbort(reason: String = "user_interrupt") {
        // 将状态置为IDLE，确保 handleAudioEvent 不再发送后续音频帧
        if (_state.value == ConversationState.LISTENING) {
            _state.value = ConversationState.IDLE
        }
        // 停止录音，确保底层不再采集与编码音频
        audioManager.stopRecording()

        // 发送中止信号到服务器，包含 session_id 与原因
        webSocketManager.sendAbort(reason)

        Log.d(TAG, "取消录音并发送中止: $reason")
    }

    /**
     * 开始下一轮对话（自动模式）
     */
    private fun startNextRound() {
        if (!_isAutoMode.value || !_isConnected.value) {
            _state.value = ConversationState.IDLE
            return
        }

        _standby.value = false
        _state.value = ConversationState.LISTENING
        audioManager.startRecording()
        
        // 发送开始聆听消息
        webSocketManager.sendStartListening("auto")
        Log.d(TAG, "开始下一轮自动对话")
    }

    /**
     * 发送文本消息
     */
    fun sendTextMessage(text: String) {
        if (!_isConnected.value || text.isBlank()) {
            return
        }
        // 发送唤醒词检测消息
        webSocketManager.sendTextRequest(text)
        _state.value = ConversationState.PROCESSING
        Log.d(TAG, "发送文本消息: $text")
    }

    /**
     * 发送初始化消息（设备激活时使用，不添加到对话列表）
     */
    private fun sendInitializationMessage() {
        // 发送"初始化"文本消息，但不添加到对话列表
        webSocketManager.sendTextRequest("初始化")
        Log.d(TAG, "发送设备初始化消息")
    }

    /** 本地语音指令词表：说这些词不需要服务端 LLM 编排，立即在本机执行 */
    private val exitAppWords = listOf(
        "退出应用", "关闭应用", "退出小智", "关闭小智", "退出程序", "关闭程序",
        "退出软件", "关闭软件", "退下吧", "退出吧"
    )
    private val hangupWords = listOf(
        "挂断", "结束对话", "退出对话", "停止对话", "不聊了", "别聊了", "别说了",
        "不用说了", "结束", "再见", "拜拜", "先这样", "闭嘴", "到此为止"
    )

    /**
     * 处理 STT 文本里的本地控制指令，返回是否已消费（消费后不再进入 PROCESSING）
     */
    private fun handleVoiceCommand(text: String): Boolean {
        val t = text.trim().replace(Regex("[，。！？、,.!?\\s]"), "")
        if (t.isEmpty()) return false
        // 「退出」单独说就是退出应用（用户明确要求），复合词如「退出对话」走挂断
        if (t == "退出" || t == "退下" || exitAppWords.any { t.contains(it) }) {
            hangUp("exit_app")
            addMessage(Message(role = MessageRole.SYSTEM, content = "收到退出指令，正在退出应用"))
            _exitApp.tryEmit(Unit)
            return true
        }
        if (hangupWords.any { t == it || t.contains(it) }) {
            hangUp("voice_hangup")
            if (_isConnected.value) enterStandby()
            addMessage(Message(role = MessageRole.SYSTEM,
                content = if (_isConnected.value) "收到「挂断」，已进入待机；说句话可语音唤醒"
                else "收到「挂断」，已结束对话"))
            return true
        }
        // 音量指令：本机直接执行，不依赖服务端是否把意图编排成 MCP tools/call。
        // 返回 false 让对话继续走 PROCESSING，服务端仍可正常回复；
        // 若服务端随后又下发 tools/call，由 suppressRemoteVolume() 挡住重复调节。
        when (val vol = VoiceVolumeParser.parse(t)) {
            is VoiceVolumeParser.Intent.Absolute -> {
                lastLocalVolumeAt = System.currentTimeMillis()
                val r = phoneController.setVolumePercent(vol.value)
                addMessage(Message(role = MessageRole.SYSTEM, content = "语音调音量：$r"))
                Log.d(TAG, "本地语音音量指令 → $r")
                return false
            }
            is VoiceVolumeParser.Intent.Relative -> {
                lastLocalVolumeAt = System.currentTimeMillis()
                val r = phoneController.adjustVolume(vol.delta)
                addMessage(Message(role = MessageRole.SYSTEM, content = "语音调音量：$r"))
                Log.d(TAG, "本地语音音量指令 → $r")
                return false
            }
            VoiceVolumeParser.Intent.Query -> {
                val v = phoneController.getVolumePercent()
                addMessage(Message(role = MessageRole.SYSTEM, content = "当前媒体音量：$v%"))
                return false
            }
            VoiceVolumeParser.Intent.None -> {}
        }
        return false
    }

    /** 挂断：退出自动连续对话、停录停播、通知服务端中止、回到空闲（不断开连接） */
    fun hangUp(reason: String = "user_hangup") {
        Log.d(TAG, "挂断对话: $reason")
        _isAutoMode.value = false
        commandHangup = true
        _emotion.value = ""
        audioManager.stopRecording()
        audioManager.stopPlaying()
        webSocketManager.sendAbort(reason)
        _state.value = ConversationState.IDLE
    }

    /** 「开始」按钮：未连接先连（连上后自动进入对话），已连接直接开始一轮自动对话 */
    fun startCall() {
        if (!_isConnected.value) {
            connect()
        } else if (_state.value == ConversationState.IDLE) {
            startAutoConversation()
        }
    }

    /** 「待机」按钮：结束当前对话但不断开连接，开启低耗语音唤醒监听 */
    @SuppressLint("MissingPermission")
    fun enterStandby() {
        if (!_isConnected.value) {
            // 没连接时待机只停本地音频，不启动监听
            audioManager.stopWakeMonitor()
            audioManager.stopRecording()
            audioManager.stopPlaying()
            _standby.value = false
            return
        }
        hangUp("standby")
        _standby.value = true
        audioManager.startWakeMonitor {
            // 回调在音频 IO 线程，切回主线程启动对话
            viewModelScope.launch {
                if (!_standby.value) return@launch
                Log.d(TAG, "待机语音唤醒 → 开始对话")
                _standby.value = false
                audioManager.stopWakeMonitor()
                addMessage(Message(role = MessageRole.SYSTEM, content = "已唤醒，开始对话"))
                if (_state.value == ConversationState.IDLE) startAutoConversation()
            }
        }
    }

    /** 「挂断」按钮：退出待机、关闭唤醒监听、完全断开连接 */
    fun fullHangup() {
        _standby.value = false
        audioManager.stopWakeMonitor()
        disconnect()
    }

    /** 导入自定义动画后通知形象层重载 */
    fun bumpMotion() {
        _motionVersion.value = _motionVersion.value + 1
    }

    /**
     * 打断当前对话
     */
    fun interrupt() {
        audioManager.stopPlaying()
        audioManager.stopRecording()
        
        // 发送中断消息
        webSocketManager.sendAbort("user_interrupt")
        
        // 退出自动模式
        _isAutoMode.value = false
        _state.value = ConversationState.IDLE
        Log.d(TAG, "用户打断对话")
    }

    /**
     * 断开连接并停止所有操作
     */
    fun disconnect() {
        Log.d(TAG, "正在断开连接...")
        commandHangup = false
        _standby.value = false
        audioManager.stopWakeMonitor()
        audioManager.stopRecording()
        audioManager.stopPlaying()
        webSocketManager.disconnect()
        _isConnected.value = false
        _state.value = ConversationState.IDLE
        _isAutoMode.value = false
    }

    /**
     * 更新助手消息（用于流式输出）
     */
    private fun updateAssistantMessage(text: String) {
        val currentMessages = _messages.value.toMutableList()
        if (currentMessages.isNotEmpty() && currentMessages.last().role == MessageRole.ASSISTANT) {
            val lastMessage = currentMessages.last()
            // 如果最后一条消息是助手发的，则追加内容
            currentMessages[currentMessages.size - 1] = lastMessage.copy(
                content = lastMessage.content + text
            )
            _messages.value = currentMessages
        } else {
            // 否则新增一条助手消息
            addMessage(Message(
                role = MessageRole.ASSISTANT,
                content = text
            ))
        }
    }

    /**
     * 同步助手消息（用于确保 sentence_end 的完整性）
     */
    private fun syncAssistantMessage(text: String) {
        val currentMessages = _messages.value.toMutableList()
        if (currentMessages.isNotEmpty() && currentMessages.last().role == MessageRole.ASSISTANT) {
            val lastMessage = currentMessages.last()
            // 如果最后一条消息长度小于新收到的完整文本，则更新它
            if (lastMessage.content.length < text.length) {
                currentMessages[currentMessages.size - 1] = lastMessage.copy(content = text)
                _messages.value = currentMessages
            }
        } else {
            addMessage(Message(role = MessageRole.ASSISTANT, content = text))
        }
    }

    /**
     * 停止自动对话模式
     */
    fun stopAutoConversation() {
        _isAutoMode.value = false
        audioManager.stopRecording()
        audioManager.stopPlaying()
        
        // 发送中断消息
        webSocketManager.sendAbort("stop_auto_mode")
        
        _state.value = ConversationState.IDLE
        Log.d(TAG, "停止自动对话模式")
    }

    /**
     * 添加消息到列表
     */
    private fun addMessage(message: Message) {
        _messages.value = _messages.value + message
    }

    /**
     * 清除错误消息
     */
    fun clearError() {
        _errorMessage.value = null
    }

    /**
     * 清除对话历史
     */
    fun clearMessages() {
        _messages.value = emptyList()
    }

    /**
     * 重新连接
     */
    fun reconnect() {
        webSocketManager.disconnect()
        connectToServer()
    }

    /**
     * 测试音频播放
     */
    fun testAudioPlayback() {
        audioManager.testAudioPlayback()
    }

    /**
     * 切换字幕显示状态
     */
    fun toggleSubtitles() {
        _showSubtitles.value = !_showSubtitles.value
        Log.d(TAG, "字幕显示状态切换为: ${_showSubtitles.value}")
    }

    /**
     * 处理MCP消息
     */
    private fun handleMCPMessage(message: String) {
        Log.d(TAG, "收到MCP/IoT消息: $message")
        mcpHandler.handle(message)
    }

    /** 供本地控制面板直接调用（不连服务也能测试手机控制能力） */
    fun phone(): PhoneController = phoneController

    override fun onCleared() {
        super.onCleared()
        audioManager.cleanup()
        webSocketManager.cleanup()
    }
}