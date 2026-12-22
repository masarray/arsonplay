package com.arsonplay.mixer

import android.content.Context
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject

internal enum class Page(val title: String) {
    MIX("MIX"), GAIN("INPUT GAIN"), AUX("AUX SENDS"), FX("FX SENDS"),
    METERS("METER OVERVIEW"), PLAYER("PLAYER"), SONKU("8D SONKU"), EDIT("CHANNEL EDIT"),
    EQ("PARAMETRIC EQ"), COMP("COMPRESSOR"), LIMITER("LIMITER"), ENHANCER("ENHANCER"), GATE("NOISE GATE / EXPANDER"),
    CHANNEL_AUX("AUX SENDS"), CHANNEL_FX("FX SENDS"), FX_EDIT("FX EDIT"),
    IO("ROUTING / SMART I/O"), SESSION("SNAPSHOTS"), MONITOR("MONITOR MIX"), AUX_EQ("AUX OUTPUT EQ")
}

internal enum class Tone(val asset: String, val rgb: Int) {
    GREEN("emerald_green", 0x45bc8a), LIME("lime_green", 0xb3d768),
    BLUE("sapphire_blue", 0x739be6), ICE("ice_cyan", 0x79cfdd),
    TEAL("teal", 0x51b9b2), GOLD("amber_gold", 0xd6af52),
    PURPLE("amethyst_purple", 0xa98bdc), PINK("rose_pink", 0xda8ab4),
    CHAMPAGNE("champagne", 0xd8c3a0), GRAPHITE("graphite", 0x89949e),
    SILVER("original_silver", 0xc3cbd0), COPPER("copper_orange", 0xe78450),
    RUBY("ruby_red", 0xe46a6c);

    val color: Int get() = rgb or 0xff000000.toInt()
}

internal data class Band(var hz: Float, var db: Float, var q: Float, val tone: Tone)
internal const val PEQ_BANDS = 10
internal const val DS_DEFAULT_HZ = 6500f
internal fun defaultBands() = arrayOf(
    Band(155f, 9.6f, 1f, Tone.GREEN), Band(1800f, -5.5f, 1.6f, Tone.RUBY),
    Band(5000f, -0.5f, 2.4f, Tone.PURPLE), Band(10000f, 0f, 1f, Tone.GOLD),
    Band(15500f, 0f, 1f, Tone.ICE),
    Band(40f, 0f, 1f, Tone.BLUE), Band(330f, 0f, 1f, Tone.TEAL),
    Band(800f, 0f, 1f, Tone.LIME), Band(3100f, 0f, 1f, Tone.PINK),
    Band(7400f, 0f, 1f, Tone.COPPER)
)

internal class Channel(val id: String, val originalName: String, val tone: Tone, val initialLevel: Float, val defaultInput: String) {
    val nativeId: Int = when (id) {
        "media-reserve" -> 100
        "browser-reserve" -> 102
        "main" -> 101
        else -> id.removePrefix("ch").toInt()
    }
    var name = originalName
    var input = defaultInput
    var level = initialLevel
    var trim = 0f
    var mute = false
    var solo = false
    var pan = 0f
    var eqOn = false
    var compOn = false
    var gateOn = false
    var rta = true
    var deEsser = false
    var deEsserFrequency = DS_DEFAULT_HZ
    var deEsserThreshold = -26f
    var deEsserDepth = 8f
    var highPass = 0f
    var lowPass = 0f
    val aux = FloatArray(4) { -60f }
    val fx = FloatArray(4) { -60f }
    val sendMute = BooleanArray(8)
    val comp = compressorControls.map { it.initial }.toFloatArray()
    val gate = gateControls.map { it.initial }.toFloatArray()
    val bands = defaultBands().also { bands -> bands.forEach { it.db = 0f } }

    fun encode() = JSONObject().put("id", id).put("name", name).put("input", input)
        .put("level", level).put("trim", trim).put("mute", mute).put("solo", solo)
        .put("pan", pan).put("eqOn", eqOn).put("compOn", compOn).put("gateOn", gateOn)
        .put("rta", rta).put("deEsser", deEsser)
        .put("deEsserFrequency", deEsserFrequency).put("deEsserThreshold", deEsserThreshold).put("deEsserDepth", deEsserDepth)
        .put("highPass", highPass).put("lowPass", lowPass)
        .put("aux", JSONArray(aux.toList())).put("fx", JSONArray(fx.toList()))
        .put("sendMute", JSONArray(sendMute.toList()))
        .put("comp", JSONArray(comp.toList())).put("gate", JSONArray(gate.toList()))
        .put("bands", JSONArray(bands.map { JSONArray(listOf(it.hz, it.db, it.q)) }))

    fun decode(data: JSONObject) {
        name = data.optString("name", originalName).trim().take(24).ifBlank { originalName }
        input = data.optString("input", defaultInput).takeIf { it in inputs } ?: defaultInput
        level = data.number("level", initialLevel, -60f, 10f)
        trim = data.number("trim", 0f, -24f, 24f)
        pan = data.number("pan", 0f, -1f, 1f)
        mute = data.optBoolean("mute")
        solo = data.optBoolean("solo")
        eqOn = data.optBoolean("eqOn", false)
        compOn = data.optBoolean("compOn")
        gateOn = data.optBoolean("gateOn")
        rta = data.optBoolean("rta", true)
        // Values created before schema 5 lacked actual processing.
        deEsser = data.has("deEsserThreshold") && data.optBoolean("deEsser")
        deEsserFrequency = data.number("deEsserFrequency", DS_DEFAULT_HZ, 2500f, 12000f)
        deEsserThreshold = data.number("deEsserThreshold", -26f, -54f, -6f)
        deEsserDepth = data.number("deEsserDepth", 8f, 0f, 15f)
        highPass = data.number("highPass", 0f, 0f, 400f).let { if (it < 20f) 0f else it }
        lowPass = data.number("lowPass", 0f, 0f, 20000f).let { if (it < 2000f) 0f else it }
        data.read("aux", aux, -60f, 10f, -60f)
        data.read("fx", fx, -60f, 10f, -60f)
        sendMute.indices.forEach { sendMute[it] = data.optJSONArray("sendMute")?.optBoolean(it) ?: false }
        data.optJSONArray("comp")?.let { array ->
            compressorControls.forEachIndexed { i, control -> comp[i] = control.constrain(array.optDouble(i).toFloat()) }
        }
        data.optJSONArray("gate")?.let { array ->
            gateControls.forEachIndexed { i, control -> gate[i] = control.constrain(array.optDouble(i).toFloat()) }
        }
        val defaults = defaultBands().also { bands -> bands.forEach { it.db = 0f } }
        bands.forEachIndexed { i, band ->
            val values = data.optJSONArray("bands")?.optJSONArray(i)
            band.hz = values?.number(0, defaults[i].hz, 20f, 20000f) ?: defaults[i].hz
            band.db = values?.number(1, defaults[i].db, -18f, 18f) ?: defaults[i].db
            band.q = values?.number(2, defaults[i].q, 0.2f, 12f) ?: defaults[i].q
        }
    }

    companion object {
        const val playerReturn = "PLAYER RETURN"
        val inputs = listOf("UNASSIGNED", "INPUT L → L/R", "INPUT R → L/R", "INPUT L/R", "LOCAL MEDIA", playerReturn, "BROWSER PCM")
    }
}

internal class MixerState(context: Context) {
    val channels = listOf(
        Channel("ch1", "VOCAL 1", Tone.GREEN, -0.6f, Channel.inputs[1]),
        Channel("ch2", "VOCAL 2", Tone.LIME, -4.7f, Channel.inputs[2]),
        Channel("ch3", "MUSIC 1", Tone.BLUE, -10.7f, Channel.inputs[4]),
        Channel("ch4", "MUSIC 2", Tone.ICE, -15.3f, Channel.inputs[0]),
        Channel("ch5", "AUX IN", Tone.TEAL, -0.9f, Channel.inputs[0]),
        Channel("ch6", "GUITAR", Tone.GOLD, -7.4f, Channel.inputs[0]),
        Channel("ch7", "KEYS", Tone.PURPLE, -21f, Channel.inputs[0]),
        Channel("ch8", "FX RTN", Tone.PINK, -4f, Channel.inputs[0]),
        Channel("ch9", "CH 9", Tone.CHAMPAGNE, 2f, Channel.inputs[0]),
        Channel("ch10", "CH 10", Tone.GRAPHITE, -28f, Channel.inputs[0]),
        Channel("ch11", "CH 11", Tone.SILVER, -60f, Channel.inputs[0]),
        Channel("ch12", "CH 12", Tone.SILVER, -60f, Channel.inputs[0]),
        Channel("media-reserve", "MEDIA", Tone.BLUE, 0f, "LOCAL MEDIA"),
        Channel("browser-reserve", "BROWSER", Tone.RUBY, 0f, "BROWSER PCM")
    )
    val mediaReserve get() = channels[12]
    val browserReserve get() = channels[13]
    var outputPatch = 0
    var pflChannel = -1
    val main = Channel("main", "MAIN", Tone.COPPER, 0f, Channel.inputs[0])
    private val all = channels + main
    val auxBuses = FloatArray(4)
    val auxEq = FloatArray(12)
    var reverbDamping = .55f
    val fxBuses = FloatArray(4)
    val auxPre = BooleanArray(4)
    val fxPre = BooleanArray(4)
    val busMute = BooleanArray(8)
    val fxTime = fxTimeDefault.copyOf()
    var pongDivision = DelayDivision.EIGHTH
    val fxShape = fxShapeDefault.copyOf()
    var page = Page.MIX
    var bank = 0
    var selected = 0
    var band = 0
    var auxBus = 0
    var fxBus = 0
    var demo = false
    var sonKuOn = false
    var browserSonKuOn = false
    val browserSonKu = BrowserSonKu()
    var editingMain = false
    var limiterOn = false
    var limiterTruePeak = false
    var limiterCeiling = -1f
    var limiterRelease = 120f
    var enhancerOn = false
    val enhancer = enhancerDefaults.copyOf()
    var inputDevice = ""
    var outputDevice = ""
    val safeChannels = mutableSetOf<String>()
    var protectOutput = true
    var activeScene = 0
        private set
    val viewGroups = IntArray(3)
    val muteGroups = IntArray(3)
    var viewGroup = -1
    var activeMuteGroups = 0
    var muteFx = false
    var monitorMic = -1
    var monitorMe = 0f
    var monitorBand = 0f

    fun visibleIndices(): List<Int> {
        val mask = viewGroups.getOrElse(viewGroup) { 0 }
        return if (mask == 0) channels.indices.toList() else channels.indices.filter { mask and (1 shl it) != 0 }
    }

    fun effectiveMuteMask(): Int {
        var mask = 0
        muteGroups.forEachIndexed { index, group ->
            if (activeMuteGroups and (1 shl index) != 0) mask = mask or group
        }
        return mask
    }

    val channel: Channel get() = if (editingMain) main else channels[selected]
    var onChange: (() -> Unit)? = null

    private val preferences = context.getSharedPreferences("arsonplay-session", Context.MODE_PRIVATE)
    private val handler = Handler(Looper.getMainLooper())
    private val save = Runnable { flush() }

    init {
        load(preferences.getString("current", null), restorePage = true)
    }

    fun changed(audio: Boolean = true) {
        handler.removeCallbacks(save)
        handler.postDelayed(save, 450)
        if (audio) onChange?.invoke()
    }

    fun flush() {
        handler.removeCallbacks(save)
        preferences.edit().putString("current", capture().toString()).apply()
    }

    fun snapshotExists(slot: Int) = preferences.contains("snapshot-$slot")

    fun sceneName(slot: Int): String = snapshot(slot)?.optString("sceneName").orEmpty().ifBlank { "Snapshot $slot" }

    private fun snapshot(slot: Int): JSONObject? =
        preferences.getString("snapshot-$slot", null)?.let { runCatching { JSONObject(it) }.getOrNull() }

    fun saveSnapshot(slot: Int, name: String) {
        activeScene = slot
        preferences.edit().putString("snapshot-$slot", capture().put("sceneName", name).toString()).apply()
        changed(false)
    }

    fun renameSnapshot(slot: Int, name: String) {
        val saved = snapshot(slot) ?: return
        preferences.edit().putString("snapshot-$slot", saved.put("sceneName", name).toString()).apply()
    }

    fun deleteSnapshot(slot: Int) {
        preferences.edit().remove("snapshot-$slot").apply()
        if (activeScene == slot) { activeScene = 0; changed(false) }
    }

    fun recallSnapshot(slot: Int) {
        val saved = snapshot(slot) ?: return
        if (!isSession(saved)) return
        load(saved.toString(), restorePage = false, recalling = true)
        activeScene = slot
        changed()
    }

    fun exportSession(): String {
        val scenes = JSONArray()
        for (slot in 1..4) {
            val saved = preferences.getString("snapshot-$slot", null)
            scenes.put(saved?.let(::JSONObject) ?: JSONObject.NULL)
        }
        return JSONObject().put("format", "ArSonPlay session").put("current", capture())
            .put("snapshots", scenes).toString(2)
    }

    fun importSession(raw: String): Boolean {
        val bundle = runCatching { JSONObject(raw) }.getOrNull() ?: return false
        val current = bundle.optJSONObject("current") ?: return false
        val scenes = bundle.optJSONArray("snapshots") ?: return false
        if (bundle.optString("format") != "ArSonPlay session" || scenes.length() != 4 ||
            !isSession(current) || (0..3).any { !scenes.isNull(it) && scenes.optJSONObject(it)?.let(::isSession) != true }) {
            return false
        }
        // Validate the whole bundle before touching either the active mix or snapshots.
        load(current.toString(), restorePage = false)
        inputDevice = current.optString("inputDevice")
        outputDevice = current.optString("outputDevice")
        pflChannel = -1
        val editor = preferences.edit().putString("current", capture().toString())
        for (slot in 1..4) {
            val scene = scenes.optJSONObject(slot - 1)
            if (scene == null) editor.remove("snapshot-$slot") else editor.putString("snapshot-$slot", scene.toString())
        }
        editor.apply()
        changed()
        return true
    }

    private fun isSession(data: JSONObject): Boolean {
        val rows = data.optJSONArray("channels") ?: return false
        val ids = (0 until rows.length()).mapNotNull { rows.optJSONObject(it)?.optString("id") }
        return data.optInt("schema") in 1..5 && ids.size == rows.length() &&
            ids.toSet().size == ids.size && ids.contains("main") && channels.take(12).all { it.id in ids }
    }

    private fun capture() = JSONObject().put("schema", 5).put("channels", JSONArray(all.map { it.encode() }))
        .put("safeChannels", JSONArray(safeChannels.toList())).put("protectOutput", protectOutput)
        .put("activeScene", activeScene).put("muteFx", muteFx)
        .put("viewGroups", JSONArray(viewGroups.toList())).put("muteGroups", JSONArray(muteGroups.toList()))
        .put("auxEq", JSONArray(auxEq.toList())).put("reverbDamping", reverbDamping)
        .put("viewGroup", viewGroup).put("activeMuteGroups", activeMuteGroups)
        .put("monitorMic", monitorMic).put("monitorMe", monitorMe).put("monitorBand", monitorBand)
        .put("page", page.name).put("bank", bank).put("selected", selected).put("band", band)
        .put("auxBus", auxBus).put("fxBus", fxBus).put("explicitDemo", demo)
        .put("inputDevice", inputDevice).put("outputDevice", outputDevice).put("outputPatch", outputPatch)
        .put("sonKuOn", sonKuOn).put("browserSonKuOn", browserSonKuOn)
        .put("browserSonKu", browserSonKu.encode())
        .put("editingMain", editingMain).put("limiterOn", limiterOn)
        .put("enhancerOn", enhancerOn).put("enhancer", JSONArray(enhancer.toList()))
        .put("limiterTruePeak", limiterTruePeak).put("limiterCeiling", limiterCeiling).put("limiterRelease", limiterRelease)
        .put("auxBuses", JSONArray(auxBuses.toList())).put("fxBuses", JSONArray(fxBuses.toList()))
        .put("busMute", JSONArray(busMute.toList()))
        .put("pongDivision", pongDivision.name)
        .put("fxTime", JSONArray(fxTime.toList())).put("fxShape", JSONArray(fxShape.toList()))
        .put("auxPre", JSONArray(auxPre.toList())).put("fxPre", JSONArray(fxPre.toList()))

    private fun load(raw: String?, restorePage: Boolean, recalling: Boolean = false) {
        val data = raw?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return
        val schema = data.optInt("schema")
        if (schema !in 1..5) return
        val saved = data.optJSONArray("channels") ?: return
        val byId = (0 until saved.length()).mapNotNull { saved.optJSONObject(it) }.associateBy { it.optString("id") }
        val protected = if (recalling) safeChannels else emptySet()
        val exclusive = setOf("LOCAL MEDIA", "BROWSER PCM", Channel.playerReturn)
        val retainedSources = channels.filter { it.id in protected }.map { it.input }.filter { it in exclusive }.toSet()
        all.forEach { channel ->
            if (channel.id in protected) return@forEach
            byId[channel.id]?.let(channel::decode)
            if (channel !== mediaReserve && channel !== browserReserve && channel.input in retainedSources)
                channel.input = "UNASSIGNED"
            // Existing editor states were previews, not audible effects. Keep
            // the saved settings but require deliberate enable on first migration.
            if (schema == 1 || (schema < 3 && channel === main)) { channel.eqOn = false; channel.compOn = false }
        }
        mediaReserve.input = "LOCAL MEDIA"
        browserReserve.input = "BROWSER PCM"
        if (!recalling || !protectOutput) {
            val patch = data.optInt("outputPatch", 0).coerceIn(0, splitPfl)
            if (patch != outputPatch) pflChannel = -1
            outputPatch = patch
        }
        sonKuOn = data.optBoolean("sonKuOn", false)
        browserSonKuOn = data.optBoolean("browserSonKuOn", false)
        browserSonKu.restore(data.optJSONArray("browserSonKu"))
        if (main.id !in protected) {
            limiterOn = data.optBoolean("limiterOn", false)
            limiterTruePeak = data.optBoolean("limiterTruePeak")
            limiterCeiling = data.number("limiterCeiling", -1f, -24f, 0f)
            limiterRelease = data.number("limiterRelease", 120f, 10f, 1000f)
            enhancerOn = data.optBoolean("enhancerOn", false)
            val values = data.optJSONArray("enhancer")
            for (i in enhancer.indices) {
                enhancer[i] = values?.number(i, enhancerDefaults[i],
                    if (i == 5) -12f else 0f, if (i == 5) 6f else 1f) ?: enhancerDefaults[i]
            }
        }
        if (!recalling) {
            bank = data.optInt("bank").coerceIn(channels.indices)
            selected = data.optInt("selected").coerceIn(channels.indices)
            band = data.optInt("band").coerceIn(0, channel.bands.lastIndex)
            auxBus = data.optInt("auxBus").coerceIn(0, 3)
            fxBus = data.optInt("fxBus").coerceIn(0, 3)
            safeChannels.clear()
            val savedSafes = data.optJSONArray("safeChannels")
            all.filter { channel ->
                (0 until (savedSafes?.length() ?: 0)).any { savedSafes?.optString(it) == channel.id }
            }.forEach { safeChannels.add(it.id) }
            protectOutput = data.optBoolean("protectOutput", true)
            activeScene = data.optInt("activeScene").coerceIn(0, 4)
            for (i in viewGroups.indices) {
                val mask = (1 shl channels.size) - 1
                viewGroups[i] = (data.optJSONArray("viewGroups")?.optInt(i) ?: 0) and mask
                muteGroups[i] = (data.optJSONArray("muteGroups")?.optInt(i) ?: 0) and mask
            }
            viewGroup = data.optInt("viewGroup", -1).coerceIn(-1, viewGroups.lastIndex)
            activeMuteGroups = data.optInt("activeMuteGroups") and 7
            muteFx = data.optBoolean("muteFx")
            monitorMic = data.optInt("monitorMic", -1).coerceIn(-1, channels.lastIndex)
            monitorMe = data.number("monitorMe", 0f, -60f, 6f)
            monitorBand = data.number("monitorBand", 0f, -60f, 6f)
        }
        // Legacy preview/demo state is intentionally not restored into live operation.
        demo = false
        if (restorePage) {
            page = Page.entries.find { it.name == data.optString("page") } ?: Page.MIX
            editingMain = page in setOf(Page.LIMITER, Page.ENHANCER) || (page in setOf(Page.EDIT, Page.EQ, Page.COMP) && data.optBoolean("editingMain", false))
            inputDevice = data.optString("inputDevice")
            outputDevice = data.optString("outputDevice")
        }
        auxEq.fill(0f)
        data.read("auxEq", auxEq, -12f, 12f, 0f)
        reverbDamping = data.number("reverbDamping", .55f, 0f, 1f)
        data.read("auxBuses", auxBuses, -60f, 10f, 0f)
        data.read("fxBuses", fxBuses, -60f, 10f, 0f)
        pongDivision = DelayDivision.entries.find { it.name == data.optString("pongDivision") } ?: DelayDivision.EIGHTH
        busMute.indices.forEach { busMute[it] = data.optJSONArray("busMute")?.optBoolean(it) ?: false }
        for (i in 0..3) {
            fxTime[i] = data.optJSONArray("fxTime")?.number(i, fxTimeDefault[i], fxTimeMin[i], fxTimeMax[i]) ?: fxTimeDefault[i]
            fxShape[i] = data.optJSONArray("fxShape")?.number(i, fxShapeDefault[i], 0f, fxShapeMax[i]) ?: fxShapeDefault[i]
            auxPre[i] = data.optJSONArray("auxPre")?.optBoolean(i) ?: false
            fxPre[i] = data.optJSONArray("fxPre")?.optBoolean(i) ?: false
        }
    }
}

private fun JSONObject.number(key: String, default: Float, min: Float, max: Float) =
    optDouble(key, default.toDouble()).toFloat().safe(default, min, max)
private fun JSONArray.number(key: Int, default: Float, min: Float, max: Float) =
    optDouble(key, default.toDouble()).toFloat().safe(default, min, max)
private fun Float.safe(default: Float, min: Float, max: Float) = if (isFinite()) coerceIn(min, max) else default
private fun JSONObject.read(key: String, target: FloatArray, min: Float, max: Float, default: Float) {
    val array = optJSONArray(key) ?: return
    target.indices.forEach { target[it] = array.number(it, default, min, max) }
}

internal val fxTimeDefault = floatArrayOf(71f, 250f, 31f, 18f)
internal val fxTimeMin = floatArrayOf(1f, 40f, 12f, 8f)
internal val fxTimeMax = floatArrayOf(145f, PONG_MAX_MS, 80f, 30f)
internal val fxShapeDefault = floatArrayOf(.55f, .38f, .29f, 2f)
internal val fxShapeMax = floatArrayOf(.72f, .72f, .65f, 6f)

internal const val firstSplitAux = 5
internal const val splitPfl = 9

internal val enhancerDefaults = floatArrayOf(.65f, .55f, .55f, .60f, .30f, 0f, 1f)
