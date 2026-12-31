package com.xiaozhi.ai.ui

import android.graphics.ImageDecoder
import android.graphics.drawable.AnimatedImageDrawable
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.VideoView
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.xiaozhi.ai.R
import com.xiaozhi.ai.viewmodel.ConversationState
import com.xiaozhi.ai.viewmodel.ConversationViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/**
 * 动态图版形象 + 表情互动。
 *
 * · 说话/眨眼/呼吸由 assets 里真正的 animated WebP 循环播放，不在脸上画任何东西
 * · 表情互动改用「表情徽章」：说话时在人物旁边弹入 emoji 圆牌，随节奏随机切换、
 *   服务端 llm emotion 优先映射，弹簧动画进出 + 轻微摇摆，不再僵硬
 * · 点击人物已去掉僵硬姿势帧与文字回复，只留极轻涟漪/光晕；对话功能不变
 * · 连续对话（语音唤醒）状态与挂断提示直接显示在画面上
 */
private const val TAU = 6.2831853f
private const val FRAME_RATIO = 760f / 1240f

private val MoodColors = listOf(
    Color(0xFFA08CFF), Color(0xFFFFD36E), Color(0xFFFF9EC4),
    Color(0xFF7FA8E0), Color(0xFFB6F0C0), Color(0xFFFF8A8A)
)

/** 说话时轮换的表情池（徽章里显示，不贴在脸上，不存在对不齐问题） */
private val EmojiPool = listOf("😊", "😉", "🥰", "😮", "🤔", "😄", "😌", "😋", "✨", "💬")

/** 服务端 llm emotion 字段 → 表情徽章 */
private fun mapEmotion(emotion: String): String? {
    val e = emotion.lowercase()
    return when {
        e.contains("happy") || e.contains("joy") || e.contains("开心") || e.contains("高兴") -> "😄"
        e.contains("love") || e.contains("affection") || e.contains("喜欢") || e.contains("爱") -> "🥰"
        e.contains("sad") || e.contains("难过") || e.contains("伤心") -> "😢"
        e.contains("angry") || e.contains("生气") || e.contains("愤怒") -> "😠"
        e.contains("surpris") || e.contains("惊讶") || e.contains("shock") -> "😮"
        e.contains("think") || e.contains("思考") || e.contains("疑惑") -> "🤔"
        e.contains("sleep") || e.contains("困") -> "😴"
        e.contains("wink") || e.contains("眨眼") -> "😉"
        e.contains("neutral") || e.contains("平静") -> "😊"
        else -> null
    }
}

/** 播放 assets 下的 animated WebP（全彩透明、循环），由系统 ImageDecoder 驱动 */
@Composable
private fun WebpAnimation(asset: String, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    AndroidView(
        factory = { ctx ->
            ImageView(ctx).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                clipToOutline = false
            }
        },
        update = { iv ->
            if (iv.getTag(R.id.portrait_asset_tag) != asset) {
                try {
                    val src = ImageDecoder.createSource(context.assets, asset)
                    val dr = ImageDecoder.decodeDrawable(src)
                    iv.setImageDrawable(dr)
                    (dr as? AnimatedImageDrawable)?.start()
                    iv.setTag(R.id.portrait_asset_tag, asset)
                } catch (_: Throwable) {
                    iv.setImageResource(R.drawable.anim_idle)
                }
            }
        },
        modifier = modifier
    )
}

/** 播放内置或导入的 GIF / animated WebP / MP4 循环动画（说话时切成说话素材） */
@Composable
private fun MotionPlayer(src: MotionAssets.Source, modifier: Modifier = Modifier) {
    if (src.video) {
        AndroidView(
            factory = { ctx ->
                VideoView(ctx).apply {
                    layoutParams = FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT)
                    setBackgroundColor(android.graphics.Color.TRANSPARENT)
                    // SurfaceView 的 surface 默认不透明黑：尺寸有 1px 误差就会露黑边。
                    // 声明成半透明，未铺满的区域透出窗口浅色背景而不是黑色。
                    holder.setFormat(android.graphics.PixelFormat.TRANSLUCENT)
                    // 不申请音频焦点，避免与 TTS 语音播放互相抢焦点；视频源已去音轨，再静音兜底
                    setAudioFocusRequest(android.media.AudioManager.AUDIOFOCUS_NONE)
                    setVideoPath(src.path)
                    setOnPreparedListener { mp ->
                        mp.setVolume(0f, 0f)
                        // 有比例舍入误差时裁切填满，不做 letterbox（letterbox 区域是黑的）
                        runCatching {
                            mp.setVideoScalingMode(
                                android.media.MediaPlayer.VIDEO_SCALING_MODE_SCALE_TO_FIT_WITH_CROPPING)
                        }
                        mp.isLooping = true
                        start()
                    }
                    setOnErrorListener { _, _, _ -> true }
                    tag = src.path
                }
            },
            update = { vv ->
                if (vv.tag != src.path) {
                    vv.tag = src.path
                    vv.setVideoPath(src.path)
                }
            },
            modifier = modifier
        )
    } else {
        AndroidView(
            factory = { ctx ->
                ImageView(ctx).apply {
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    clipToOutline = false
                }
            },
            update = { iv ->
                if (iv.getTag(R.id.portrait_asset_tag) != src.path) {
                    try {
                        val dr = ImageDecoder.decodeDrawable(ImageDecoder.createSource(File(src.path)))
                        iv.setImageDrawable(dr)
                        (dr as? AnimatedImageDrawable)?.start()
                        iv.setTag(R.id.portrait_asset_tag, src.path)
                    } catch (_: Throwable) {
                        iv.setImageResource(R.drawable.anim_idle)
                    }
                }
            },
            modifier = modifier
        )
    }
}

@Composable
fun AnimatedPortrait(
    state: ConversationState,
    isConnected: Boolean,
    viewModel: ConversationViewModel,
    modifier: Modifier = Modifier
) {
    val scope = rememberCoroutineScope()
    val infinite = rememberInfiniteTransition(label = "portrait")
    val emotion by viewModel.emotion.collectAsState()
    val autoMode by viewModel.autoMode.collectAsState()
    val standby by viewModel.standby.collectAsState()
    val motionVersion by viewModel.motionVersion.collectAsState()
    val context = LocalContext.current

    val talk by infinite.animateFloat(0f, 1f,
        infiniteRepeatable(tween(260, easing = LinearEasing), RepeatMode.Reverse), label = "talk")
    val halo by infinite.animateFloat(0f, 1f,
        infiniteRepeatable(tween(1700, easing = LinearEasing), RepeatMode.Reverse), label = "halo")
    val phase by infinite.animateFloat(0f, 1f,
        infiniteRepeatable(tween(9000, easing = LinearEasing)), label = "phase")
    val sway by infinite.animateFloat(0f, 1f,
        infiniteRepeatable(tween(4200, easing = LinearEasing), RepeatMode.Reverse), label = "sway")

    var mood by remember { mutableStateOf(0) }
    var ripple by remember { mutableStateOf(Offset.Zero) }
    var rippleOn by remember { mutableStateOf(false) }
    var pressed by remember { mutableStateOf(false) }
    var holdJob by remember { mutableStateOf<Job?>(null) }
    var startedHold by remember { mutableStateOf(false) }

    val moodColor = MoodColors[mood]
    val speaking = state == ConversationState.SPEAKING
    val listening = state == ConversationState.LISTENING

    // 动态图：说话用律动更明显的那一段，其余用待机段（内含呼吸/眨眼脉冲）
    val asset = if (speaking) "portrait_talk.webp" else "portrait_idle.webp"
    // 用户导入的 GIF/WebP/MP4 优先：说话时播「说话动画」，待机播「待机动画」
    val motionSrc = remember(motionVersion, speaking) {
        MotionAssets.resolveFor(context, speaking)
    }

    // ===== 表情互动徽章：说话期间弹性弹入、轮换表情、随节奏轻微摇摆 =====
    var faceEmoji by remember { mutableStateOf("😊") }
    val facePop = remember { Animatable(0f) }
    LaunchedEffect(speaking, emotion) {
        if (speaking) {
            var i = 0
            while (true) {
                val mapped = mapEmotion(emotion)
                faceEmoji = if (mapped != null && i % 2 == 0) mapped else EmojiPool.random()
                facePop.snapTo(0.35f)
                facePop.animateTo(1f, spring(
                    dampingRatio = Spring.DampingRatioMediumBouncy,
                    stiffness = Spring.StiffnessLow))
                delay(1400L + Random.nextLong(0, 900))
                i++
            }
        } else {
            facePop.animateTo(0f, tween(220))
        }
    }

    // 随机眨眼节奏的柔光扫过（不贴合脸部，不做任何五官绘制）
    var blinkSweep by remember { mutableStateOf(0f) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(Random.nextLong(2600, 5200))
            blinkSweep = 1f
            delay(150)
            blinkSweep = 0f
        }
    }

    /** 点击只给极轻的涟漪与光晕反馈：不再切姿势帧、不再弹文字回复 */
    fun lightReact(x: Float, y: Float) {
        ripple = Offset(x, y)
        rippleOn = true
        scope.launch { delay(420); rippleOn = false }
        mood = (mood + 1) % MoodColors.size
    }

    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(FRAME_RATIO)
                .graphicsLayer {
                    this.rotationZ = (sway - 0.5f) * 0.45f
                }
                .pointerInput(isConnected, state, autoMode) {
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        val relX = down.position.x / size.width
                        val relY = down.position.y / size.height
                        pressed = true
                        startedHold = false
                        holdJob = scope.launch {
                            delay(180)
                            if (pressed) {
                                startedHold = true
                                if (isConnected) viewModel.startListening()
                            }
                        }
                        do { val ev = awaitPointerEvent() } while (ev.changes.any { it.pressed })
                        pressed = false
                        holdJob?.cancel()
                        if (startedHold) {
                            if (isConnected) viewModel.stopListening()
                        } else {
                            lightReact(relX, relY)
                            if (isConnected) {
                                if (state == ConversationState.LISTENING) viewModel.stopListening()
                                else if (state == ConversationState.IDLE && !autoMode) viewModel.startAutoConversation()
                                else if (autoMode) viewModel.hangUp("portrait_hangup")
                            }
                        }
                    }
                }
        ) {
            // 背景光效层（绝不绘制五官）
            Canvas(modifier = Modifier.fillMaxSize()) {
                val w = size.width; val h = size.height
                val cx = w * 0.5f; val cy = h * 0.46f
                val r = w * (0.58f + 0.05f * halo)
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(moodColor.copy(alpha = 0.22f + 0.10f * halo),
                            moodColor.copy(alpha = 0f)),
                        center = Offset(cx, cy), radius = r),
                    radius = r, center = Offset(cx, cy))
                for (i in 0..9) {
                    val a = phase * TAU + i * TAU / 10f
                    val rr = w * (0.40f + 0.035f * sin(a * 3f + phase * 6f))
                    val px = cx + rr * cos(a) * 1.05f
                    val py = cy + rr * sin(a) * 1.35f
                    val alpha = (0.25f + 0.35f * sin(phase * 8f + i)).coerceIn(0.05f, 0.6f)
                    drawCircle(color = moodColor.copy(alpha = alpha),
                        radius = w * (0.006f + 0.004f * sin(phase * 9f + i)),
                        center = Offset(px, py))
                }
                if (rippleOn) {
                    drawCircle(color = moodColor.copy(alpha = 0.35f),
                        radius = w * (0.05f + 0.16f * halo),
                        center = Offset(ripple.x * w, ripple.y * h),
                        style = Stroke(width = 2.5f))
                }
            }

            // 主形象：优先播放内置/导入的 MP4 或 GIF/WebP；否则回退内置动态图
            if (motionSrc != null) {
                MotionPlayer(src = motionSrc, modifier = Modifier.fillMaxSize())
            } else {
                WebpAnimation(asset = asset, modifier = Modifier.fillMaxSize())
            }

            // 叠加特效层：画在视频之上，保证「说话人物会动」的特效不被矩形视频盖住
            Canvas(modifier = Modifier.fillMaxSize()) {
                val w = size.width; val h = size.height
                // 眨眼节奏柔光（横向软光带，不贴合脸部、不改视频像素）
                if (blinkSweep > 0.01f) {
                    val y = h * (0.10f + 0.10f * (1f - blinkSweep))
                    drawRect(
                        brush = Brush.verticalGradient(
                            colors = listOf(Color.Transparent, Color.White.copy(alpha = 0.16f * blinkSweep),
                                Color.Transparent),
                            startY = y - h * 0.03f, endY = y + h * 0.03f),
                        topLeft = Offset(0f, y - h * 0.03f),
                        size = Size(w, h * 0.06f))
                }
                // 语音波形：画在形象下方，不遮挡脸
                if (speaking) {
                    val baseY = h * 0.90f
                    for (i in 0..15) {
                        val amp = h * (0.006f + 0.020f * kotlin.math.abs(
                            sin(phase * 18f * PI.toFloat() + i * 0.7f + talk * 5f)))
                        val x = w * (0.28f + i * 0.029f)
                        drawLine(color = moodColor.copy(alpha = 0.8f),
                            start = Offset(x, baseY - amp), end = Offset(x, baseY + amp),
                            strokeWidth = 3f)
                    }
                }
            }
        }

        // 表情互动徽章：说话时弹在人物右侧，弹簧 + 摇摆 + 轮换（不触碰脸部）
        if (facePop.value > 0.01f) {
            Box(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .offset(x = (-4).dp, y = (-96).dp)
                    .graphicsLayer {
                        val p = facePop.value
                        this.scaleX = p
                        this.scaleY = p
                        this.rotationZ = 7f * sin(phase * 7f)
                        this.translationY = -6f * sin(phase * 11f)
                        this.alpha = p
                    }
                    .size(62.dp)
                    .background(Color.White.copy(alpha = 0.92f), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Text(text = faceEmoji, fontSize = 30.sp, textAlign = TextAlign.Center)
            }
        }

        // 待机状态提示：语音唤醒监听开着
        if (standby) {
            Text(
                text = "待机 · 语音唤醒中，说句话自动开始",
                color = Color(0xFF7B68C8), fontSize = 12.sp,
                modifier = Modifier.align(Alignment.BottomCenter).offset(y = (-6).dp)
                    .padding(horizontal = 10.dp, vertical = 4.dp)
                    .background(Color.White.copy(alpha = 0.78f), CircleShape)
                    .padding(horizontal = 10.dp, vertical = 3.dp)
            )
        }

        // 连续对话状态提示：语音唤醒开着时明确告诉用户怎么挂断
        if (autoMode && !standby) {
            Text(
                text = "连续对话中 · 说「挂断」或点红键结束",
                color = Color(0xFF8A7BC8), fontSize = 12.sp,
                modifier = Modifier.align(Alignment.BottomCenter).offset(y = (-6).dp)
                    .padding(horizontal = 10.dp, vertical = 4.dp)
                    .background(Color.White.copy(alpha = 0.72f), CircleShape)
                    .padding(horizontal = 10.dp, vertical = 3.dp)
            )
        }

    }
}
