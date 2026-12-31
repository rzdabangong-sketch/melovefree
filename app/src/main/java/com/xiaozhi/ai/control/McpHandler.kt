package com.xiaozhi.ai.control

import android.util.Log
import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject

/**
 * 小智 MCP / IoT 协议处理。
 *
 * 设备（本 App）是 MCP server，服务端是 client。外层消息为
 * {"type":"mcp","session_id":...,"payload":{ JSON-RPC 2.0 }}，
 * 回包同样用 type=mcp 包裹 payload。支持 legacy 流程 initialize → tools/list → tools/call，
 * 也兼容新版网关先发 server/discover（回 -32601 让其降级到 legacy）。
 * 同时兼容旧 type=iot 的 commands 指令。
 *
 * 参考：xiaozhi-esp32 docs/mcp-protocol.md、docs/mcp-usage.md
 */
class McpHandler(
    private val controller: PhoneController,
    private val send: (String) -> Unit,
    private val onEvent: (String) -> Unit = {},
    /** 本机已按语音指令调过音量时返回 true，避免服务端重复下发导致调两次 */
    private val suppressVolume: () -> Boolean = { false }
) {
    companion object { private const val TAG = "McpHandler" }

    private val gson = Gson()

    /** 工具目录（与小智官方 self.* 命名习惯一致，便于服务端 LLM 直接选用） */
    private fun toolCatalog(): JsonArray = JsonArray().apply {
        add(tool("self.audio_speaker.set_volume",
            "Set the media volume of the Android phone (0-100).",
            props(propInt("volume", "Target volume percentage, 0-100", 0, 100)),
            listOf("volume")))
        add(tool("self.get_device_status",
            "Get current phone status: media volume, installed app count, call permission.",
            JsonObject(), emptyList()))
        add(tool("self.phone.get_installed_apps",
            "List apps installed on the phone that can be launched (name and package name).",
            props(propInt("limit", "Max number of apps to return, 1-200", 1, 200)),
            emptyList()))
        add(tool("self.phone.open_app",
            "Open/launch an app on the phone by its display name or package name.",
            props(propStr("app", "App display name (fuzzy match OK) or package name")),
            listOf("app")))
        add(tool("self.phone.make_call",
            "Make a phone call to the given number. Falls back to opening the dialer if CALL_PHONE permission is missing.",
            props(propStr("number", "Phone number to call")),
            listOf("number")))
        add(tool("self.phone.dial",
            "Open the system dialer with a number (does not place the call automatically).",
            props(propStr("number", "Phone number to dial")),
            listOf("number")))
    }

    private fun tool(name: String, desc: String, properties: JsonObject, required: List<String>): JsonObject =
        JsonObject().apply {
            addProperty("name", name)
            addProperty("description", desc)
            add("inputSchema", JsonObject().apply {
                addProperty("type", "object")
                add("properties", properties)
                add("required", JsonArray().apply { required.forEach { add(it) } })
            })
        }
    private fun props(vararg pairs: Pair<String, JsonObject>): JsonObject = JsonObject().apply {
        pairs.forEach { add(it.first, it.second) }
    }
    private fun propInt(name: String, desc: String, min: Int, max: Int): Pair<String, JsonObject> =
        name to JsonObject().apply {
            addProperty("type", "integer"); addProperty("description", desc)
            addProperty("minimum", min); addProperty("maximum", max)
        }
    private fun propStr(name: String, desc: String): Pair<String, JsonObject> =
        name to JsonObject().apply { addProperty("type", "string"); addProperty("description", desc) }

    /** 入口：处理一条 WebSocket 文本消息，返回是否需要发送响应（由 send 回调发出） */
    fun handle(text: String) {
        try {
            val outer = gson.fromJson(text, JsonObject::class.java) ?: return
            val type = outer.get("type")?.asString
            when (type) {
                "mcp" -> handleMcp(outer)
                "iot" -> handleIot(outer)
                null -> {
                    // 兼容个别服务端直接发内层 JSON-RPC（无外层 type）
                    if (outer.has("method")) handleMcp(JsonObject().apply {
                        addProperty("type", "mcp"); add("payload", outer)
                    })
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "处理 MCP/IoT 消息失败: ${e.message}", e)
        }
    }

    private fun handleMcp(outer: JsonObject) {
        val payload = outer.getAsJsonObject("payload") ?: return
        val method = payload.get("method")?.asString ?: return
        val id = payload.get("id")
        Log.d(TAG, "MCP method=$method id=$id")

        val reply = when (method) {
            "initialize" -> result(id, JsonObject().apply {
                addProperty("protocolVersion", "2024-11-05")
                add("capabilities", JsonObject().apply {
                    add("tools", JsonObject().apply { addProperty("listChanged", false) })
                })
                add("serverInfo", JsonObject().apply {
                    addProperty("name", "xiaozhi-android-portrait")
                    addProperty("version", "1.0.0")
                })
            })
            "notifications/initialized" -> null
            "tools/list" -> {
                val r = JsonObject().apply { add("tools", toolCatalog()) }
                // 新版网关带 _meta 时补上 modern 元数据字段（legacy 会忽略）
                if (payload.getAsJsonObject("params")?.has("_meta") == true ||
                    payload.getAsJsonObject("params")?.get("withUserTools") != null) {
                    r.addProperty("resultType", "complete")
                    r.addProperty("ttlMs", 60000)
                    r.addProperty("cacheScope", "private")
                }
                result(id, r)
            }
            "tools/call" -> {
                val params = payload.getAsJsonObject("params")
                val name = params?.get("name")?.asString.orEmpty()
                val args = params?.getAsJsonObject("arguments") ?: JsonObject()
                val (out, isError) = executeTool(name, args)
                onEvent("工具调用 $name → ${out.take(80)}")
                result(id, JsonObject().apply {
                    add("content", JsonArray().apply {
                        add(JsonObject().apply { addProperty("type", "text"); addProperty("text", out) })
                    })
                    addProperty("isError", isError)
                })
            }
            "server/discover" -> error(id, -32601, "Method not found (legacy MCP device)")
            else -> error(id, -32601, "Method not found: $method")
        }

        if (reply != null && id != null) {
            val out = JsonObject().apply {
                addProperty("type", "mcp")
                outer.get("session_id")?.let { add("session_id", it) }
                add("payload", reply)
            }
            send(gson.toJson(out))
        }
    }

    private fun result(id: JsonElement?, r: JsonObject): JsonObject = JsonObject().apply {
        addProperty("jsonrpc", "2.0")
        if (id != null) add("id", id)
        add("result", r)
    }
    private fun error(id: JsonElement?, code: Int, msg: String): JsonObject = JsonObject().apply {
        addProperty("jsonrpc", "2.0")
        if (id != null) add("id", id)
        add("error", JsonObject().apply { addProperty("code", code); addProperty("message", msg) })
    }

    private fun str(args: JsonObject, vararg keys: String): String {
        keys.forEach { k -> args.get(k)?.let { if (it.isJsonPrimitive) return it.asString } }
        return ""
    }
    private fun parseNumber(el: JsonElement): Int? {
        if (!el.isJsonPrimitive) return null
        val p = el.asJsonPrimitive
        val txt = try { p.asString.trim() } catch (_: Exception) { "" }
        txt.toIntOrNull()?.let { return it }
        txt.toDoubleOrNull()?.let { return it.toInt() }
        try { return p.asInt } catch (_: Exception) {}
        try { return p.asDouble.toInt() } catch (_: Exception) {}
        return null
    }

    /** 兼容不同服务端的参数名与嵌套：arguments.volume / value / parameters.volume / ... */
    private fun int(args: JsonObject, default: Int, vararg keys: String): Int {
        keys.forEach { k -> args.get(k)?.let { parseNumber(it)?.let { v -> return v } } }
        // 有些实现把参数包在 parameters / properties / input 里
        for (nest in listOf("parameters", "properties", "input", "params")) {
            args.getAsJsonObject(nest)?.let { inner ->
                keys.forEach { k -> inner.get(k)?.let { parseNumber(it)?.let { v -> return v } } }
            }
        }
        // 最后兜底：任意单个数值型字段（排除 limit 之类）
        for ((k, v) in args.entrySet()) {
            if (k == "limit" || k == "max" || k == "count") continue
            parseNumber(v)?.let { return it }
        }
        return default
    }

    /** 宽松匹配工具名，兼容不同服务端自定义命名 */
    private fun executeTool(name: String, args: JsonObject): Pair<String, Boolean> {
        val n = name.lowercase()
        return try {
            when {
                n.contains("device_status") || n.contains("get_status") || n.contains("状态") ->
                    controller.deviceStatus().toString() to false
                n.contains("volume") || n.contains("音量") || n.contains("speaker") -> {
                    if (suppressVolume()) {
                        "本机已按语音指令执行音量调节，忽略服务端重复调用（当前 ${controller.getVolumePercent()}%）" to false
                    } else {
                        val v = int(args, -1, "volume", "level", "percent", "value", "target")
                        if (v < 0) "设置音量失败：缺少 volume 参数(0-100)" to true
                        else controller.setVolumePercent(v) to false
                    }
                }
                n.contains("installed_apps") || n.contains("list_apps") || n.contains("get_apps") ||
                    n.contains("app_list") || n.contains("应用列表") ->
                    controller.appsText(int(args, 60, "limit", "max", "count")) to false
                n.contains("open_app") || n.contains("launch_app") || n.contains("start_app") ||
                    n.contains("打开应用") || n.contains("打开软件") -> {
                    val q = str(args, "app", "app_name", "package", "packageName", "name", "value")
                    val r = controller.openApp(q)
                    r to r.startsWith("打开应用失败")
                }
                n.contains("make_call") || n.contains("call_phone") || n.contains("phone_call") ||
                    n.contains("打电话") || n.contains("拨打电话") -> {
                    val num = str(args, "number", "phone", "phone_number", "value")
                    val r = controller.makeCall(num)
                    r to r.startsWith("打电话失败")
                }
                n.contains("dial") || n.contains("拨号") -> {
                    val num = str(args, "number", "phone", "phone_number", "value")
                    val r = controller.dial(num)
                    r to r.startsWith("拨号失败")
                }
                else -> "未知工具：$name。可用工具见 tools/list" to true
            }
        } catch (e: Exception) {
            "工具执行异常：${e.message}" to true
        }
    }

    /** 旧 IoT 协议：连接成功后主动上报 descriptors */
    fun iotDescriptors(): String = gson.toJson(JsonObject().apply {
        addProperty("type", "iot")
        add("descriptors", JsonArray().apply {
            add(JsonObject().apply {
                addProperty("name", "AudioSpeaker")
                addProperty("description", "手机媒体音量")
                add("properties", JsonObject().apply {
                    add("volume", JsonObject().apply { addProperty("type", "number") })
                })
                add("methods", JsonArray().apply {
                    add(JsonObject().apply {
                        addProperty("name", "SetVolume")
                        addProperty("description", "设置音量 0-100")
                    })
                })
            })
        })
    })

    private fun handleIot(outer: JsonObject) {
        val commands = outer.getAsJsonArray("commands") ?: return
        val notes = mutableListOf<String>()
        for (el in commands) {
            if (!el.isJsonObject) continue
            val c = el.asJsonObject
            val label = listOf("method", "name", "command", "type")
                .mapNotNull { c.get(it)?.asString }.joinToString(" ").lowercase()
            val args = JsonObject().apply {
                c.get("volume")?.let { add("volume", it) }
                c.get("value")?.let { add("value", it) }
                c.get("app")?.let { add("app", it) }
                c.get("number")?.let { add("number", it) }
                c.getAsJsonObject("parameters")?.entrySet()?.forEach { add(it.key, it.value) }
            }
            val toolName = when {
                label.contains("volume") || label.contains("音量") -> "self.audio_speaker.set_volume"
                label.contains("open") || label.contains("launch") -> "self.phone.open_app"
                label.contains("call") -> "self.phone.make_call"
                label.contains("app") -> "self.phone.get_installed_apps"
                else -> ""
            }
            if (toolName.isNotEmpty()) {
                if (toolName.contains("volume") && suppressVolume()) {
                    notes.add("本机已按语音指令执行，忽略服务端重复 IoT 指令")
                } else {
                    val (r, _) = executeTool(toolName, args)
                    notes.add(r)
                }
            }
        }
        onEvent("IoT 命令 ${commands.size()} 条 → ${notes.joinToString("; ").take(80)}")
        val out = JsonObject().apply {
            addProperty("type", "iot")
            outer.get("session_id")?.let { add("session_id", it) }
            add("states", JsonArray().apply {
                add(JsonObject().apply {
                    addProperty("name", "volume")
                    addProperty("value", controller.getVolumePercent())
                })
            })
        }
        send(gson.toJson(out))
    }
}
