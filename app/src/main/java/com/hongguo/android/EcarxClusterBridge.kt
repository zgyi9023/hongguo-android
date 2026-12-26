// SPDX-License-Identifier: GPL-3.0-only
package com.hongguo.android

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * ECARX instrument-cluster media bridge (Lynk & Co head units).
 *
 * Real-car finding (.10): steering-wheel keys work through the standard MediaSession, but the
 * cluster media area still shows「无媒体」— the ECARX cluster does not read MediaSession. Stock
 * apps push through the vendor facade `com.ecarx.xui.adaptapi.diminteraction.DimInteraction`
 * (in /system/framework/ecarx.adapterapi.jar on the boot classpath):
 * `DimInteraction.create(ctx).getMediaInteraction()`, then `updatePlaybackInfo(IPlaybackInfo)`
 * + `updateCurrentProgress(...)` + `updateMediaSourceTypeList(...)`, where IPlaybackInfo is a
 * vendor interface implemented here with a reflective [Proxy].
 *
 * That reference is from an older ECARX platform (Android 4.4); class/method signatures on the
 * 820A / Android 9 unit may differ. So nothing is hard-bound: candidate class names are probed,
 * the media-interaction object is enumerated by reflection, and every call is matched by method
 * name + parameter types. The IPlaybackInfo proxy answers getters by name heuristics. Any miss
 * degrades silently (logged once) and never affects playback or the MediaSession path.
 *
 * Server constraints from the reference: title/artist/album truncated at 70 UTF-8 bytes; cover
 * art only switches when the URI contains "http" and playback is playing; the service binds
 * asynchronously, so early pushes must retry (~1s) instead of giving up.
 */

internal enum class ClusterPushStatus(val label: String) {
    UNKNOWN("未检测"),
    CONNECTED("已连接"),
    NOT_FOUND("未检测到接口"),
    FAILED("推送失败"),
}

/** Truncate to at most [maxBytes] UTF-8 bytes without splitting a code point. */
internal fun truncateUtf8(text: String, maxBytes: Int = 70): String {
    if (text.toByteArray(Charsets.UTF_8).size <= maxBytes) return text
    val builder = StringBuilder()
    var used = 0
    var index = 0
    while (index < text.length) {
        val codePoint = text.codePointAt(index)
        val charCount = Character.charCount(codePoint)
        val piece = text.substring(index, index + charCount)
        val bytes = piece.toByteArray(Charsets.UTF_8).size
        if (used + bytes > maxBytes) break
        builder.append(piece)
        used += bytes
        index += charCount
    }
    return builder.toString()
}

internal data class ClusterMediaInfo(
    val title: String,
    val artist: String,
    val album: String,
    val coverUrl: String,
    val playing: Boolean,
    val positionMs: Long,
    val durationMs: Long,
)

internal fun clusterInfoFrom(info: MediaSessionInfo): ClusterMediaInfo = ClusterMediaInfo(
    title = truncateUtf8(info.title),
    artist = truncateUtf8(info.subtitle),
    album = truncateUtf8(info.album.ifBlank { info.title }),
    coverUrl = info.coverUrl,
    playing = info.playing,
    positionMs = info.positionMs.coerceAtLeast(0L),
    durationMs = info.durationMs.coerceAtLeast(0L),
)

/**
 * Answer an IPlaybackInfo getter by name heuristics. Vendor getter names vary across ECARX
 * builds (getTitle/getSongName/getArtist/...), so match on keywords; unknown getters get a
 * type-appropriate default. Pure and unit-tested.
 */
internal fun clusterGetterValue(methodName: String, returnType: Class<*>, info: ClusterMediaInfo): Any? {
    val name = methodName.lowercase()
    val value: Any? = when {
        // artist before art: "getArtist" contains "art" but is not cover art.
        name.contains("artist") || name.contains("singer") || name.contains("author") ->
            info.artist
        name.contains("cover") || name.contains("art") || name.contains("pic") ||
            name.contains("image") || name.contains("icon") || name.contains("thumb") ->
            info.coverUrl
        name.contains("album") -> info.album
        name.contains("title") || name.contains("song") || name.contains("name") ->
            info.title
        name.contains("url") || name.contains("uri") || name.contains("path") ->
            info.coverUrl
        name.contains("duration") || name.contains("length") || name.contains("total") ->
            numericFor(returnType, info.durationMs)
        name.contains("position") || name.contains("progress") || name.contains("current") ->
            numericFor(returnType, info.positionMs)
        name.contains("playing") || name.contains("isplay") -> info.playing
        name.contains("state") || name.contains("status") ->
            if (returnType == Boolean::class.javaPrimitiveType || returnType == Boolean::class.java) {
                info.playing
            } else {
                // Common ECARX/Android playback-state ints: 1 = playing-ish is not universal;
                // PlaybackState.STATE_PLAYING=3 / STATE_PAUSED=2 is the safest standard value.
                if (info.playing) 3 else 2
            }
        name.contains("source") || name.contains("type") || name.contains("id") ->
            numericFor(returnType, 0L)
        else -> null
    }
    return coerceReturn(value, returnType)
}

private fun numericFor(returnType: Class<*>, ms: Long): Any = when (returnType) {
    Int::class.javaPrimitiveType, Int::class.java -> (ms / 1000L).toInt() // vendor progress is seconds
    Long::class.javaPrimitiveType, Long::class.java -> ms
    Float::class.javaPrimitiveType, Float::class.java -> ms / 1000f
    Double::class.javaPrimitiveType, Double::class.java -> ms / 1000.0
    else -> ms
}

private fun coerceReturn(value: Any?, returnType: Class<*>): Any? {
    if (value == null) {
        return when (returnType) {
            Boolean::class.javaPrimitiveType -> false
            Int::class.javaPrimitiveType -> 0
            Long::class.javaPrimitiveType -> 0L
            Float::class.javaPrimitiveType -> 0f
            Double::class.javaPrimitiveType -> 0.0
            String::class.java -> ""
            else -> null
        }
    }
    if (returnType.isInstance(value)) return value
    return when (returnType) {
        String::class.java -> value.toString()
        Boolean::class.javaPrimitiveType, Boolean::class.java -> value == true || value == 3 || value == 1
        Int::class.javaPrimitiveType, Int::class.java -> (value as? Number)?.toInt() ?: 0
        Long::class.javaPrimitiveType, Long::class.java -> (value as? Number)?.toLong() ?: 0L
        Float::class.javaPrimitiveType, Float::class.java -> (value as? Number)?.toFloat() ?: 0f
        Double::class.javaPrimitiveType, Double::class.java -> (value as? Number)?.toDouble() ?: 0.0
        else -> null
    }
}

internal object EcarxClusterBridge {
    private const val TAG = "HGCLUSTER"
    private const val RETRY_MS = 1_000L
    private const val MAX_RETRIES = 8
    private const val PROGRESS_THROTTLE_MS = 1_000L

    private val candidateClasses = listOf(
        "com.ecarx.xui.adaptapi.diminteraction.DimInteraction",
        "com.ecarx.diminteraction.DimInteraction",
        "com.ecarx.xui.diminteraction.DimInteraction",
    )

    private val handler = Handler(Looper.getMainLooper())
    private val _status = MutableStateFlow(ClusterPushStatus.UNKNOWN)
    val status: StateFlow<ClusterPushStatus> = _status

    private var mediaInteraction: Any? = null
    private var probed = false
    private var loggedMissing = false
    private var retries = 0
    private var lastInfo: ClusterMediaInfo? = null
    private var lastPushAtMs = 0L
    private var lastPushedKey: List<Any?>? = null
    private var appContext: Context? = null

    /** Mirror the active MediaSession info to the cluster; null clears it. Never throws. */
    fun publish(context: Context, info: MediaSessionInfo?) {
        runCatching {
            appContext = context.applicationContext
            if (info == null) {
                clear()
                return
            }
            val cluster = clusterInfoFrom(info)
            lastInfo = cluster
            push(cluster, force = false)
        }.onFailure { Log.w(TAG, "publish failed", it) }
    }

    fun clear() {
        runCatching {
            val last = lastInfo ?: return
            lastInfo = null
            lastPushedKey = null
            // Push a paused/empty frame so the cluster does not keep stale info after exit.
            push(last.copy(title = "", artist = "", album = "", playing = false, positionMs = 0), force = true)
        }.onFailure { Log.w(TAG, "clear failed", it) }
    }

    private fun push(info: ClusterMediaInfo, force: Boolean) {
        val now = System.currentTimeMillis()
        val key = listOf(info.title, info.artist, info.coverUrl, info.playing, info.durationMs)
        val metaChanged = key != lastPushedKey
        if (!force && !metaChanged && now - lastPushAtMs < PROGRESS_THROTTLE_MS) return

        val interaction = ensureInteraction()
        if (interaction == null) {
            scheduleRetry()
            return
        }
        val ok = runCatching { invokePush(interaction, info, metaChanged || force) }
            .onFailure { Log.w(TAG, "cluster push failed", it) }
            .getOrDefault(false)
        if (ok) {
            retries = 0
            lastPushAtMs = now
            lastPushedKey = key
            _status.value = ClusterPushStatus.CONNECTED
        } else {
            _status.value = ClusterPushStatus.FAILED
            scheduleRetry()
        }
    }

    private fun scheduleRetry() {
        if (retries >= MAX_RETRIES) return
        retries++
        handler.removeCallbacksAndMessages(RETRY_TOKEN)
        handler.postAtTime({
            val info = lastInfo ?: return@postAtTime
            // Async service binding: early pushes can fail before the bind completes.
            mediaInteraction = null
            probed = false
            push(info, force = true)
        }, RETRY_TOKEN, android.os.SystemClock.uptimeMillis() + RETRY_MS)
    }

    private val RETRY_TOKEN = Any()

    private fun ensureInteraction(): Any? {
        mediaInteraction?.let { return it }
        if (probed) return null
        probed = true
        val context = appContext ?: return null
        for (className in candidateClasses) {
            val interaction = runCatching {
                val clazz = Class.forName(className)
                val dim = createDimInteraction(clazz, context) ?: return@runCatching null
                val getter = dim.javaClass.methods.firstOrNull {
                    it.name == "getMediaInteraction" && it.parameterCount == 0
                } ?: return@runCatching null
                getter.invoke(dim)
            }.getOrNull()
            if (interaction != null) {
                mediaInteraction = interaction
                Log.i(TAG, "ECARX media interaction found via $className: ${interaction.javaClass.name}")
                logMethods(interaction)
                return interaction
            }
        }
        if (!loggedMissing) {
            loggedMissing = true
            Log.i(TAG, "No ECARX DimInteraction API on this device; cluster push skipped")
        }
        _status.value = ClusterPushStatus.NOT_FOUND
        return null
    }

    private fun createDimInteraction(clazz: Class<*>, context: Context): Any? {
        // DimInteraction.create(Context) static factory; fall back to constructor(Context).
        clazz.methods.firstOrNull {
            it.name == "create" && it.parameterCount == 1 &&
                it.parameterTypes[0].isAssignableFrom(Context::class.java)
        }?.let { return it.invoke(null, context) }
        clazz.constructors.firstOrNull {
            it.parameterCount == 1 && it.parameterTypes[0].isAssignableFrom(Context::class.java)
        }?.let { return it.newInstance(context) }
        return null
    }

    private fun logMethods(interaction: Any) {
        runCatching {
            val names = interaction.javaClass.methods
                .filter { it.declaringClass != Any::class.java }
                .joinToString(", ") { m ->
                    "${m.name}(${m.parameterTypes.joinToString("/") { it.simpleName }})"
                }
            Log.i(TAG, "media interaction methods: $names")
        }
    }

    private fun invokePush(interaction: Any, info: ClusterMediaInfo, metaChanged: Boolean): Boolean {
        var pushed = false
        val methods = interaction.javaClass.methods
        if (metaChanged) {
            methods.firstOrNull { it.name == "updatePlaybackInfo" && it.parameterCount == 1 }
                ?.let { method ->
                    val arg = buildPlaybackInfoArg(method.parameterTypes[0], info)
                    if (arg != null) {
                        method.invoke(interaction, arg)
                        pushed = true
                    }
                }
            methods.firstOrNull { it.name == "updateMediaSourceTypeList" }
                ?.let { method ->
                    buildArgs(method, info)?.let { args ->
                        method.invoke(interaction, *args)
                        pushed = true
                    }
                }
        }
        methods.firstOrNull { it.name == "updateCurrentProgress" }
            ?.let { method ->
                buildArgs(method, info)?.let { args ->
                    method.invoke(interaction, *args)
                    pushed = true
                }
            }
        return pushed
    }

    /** IPlaybackInfo is a vendor interface: implement it with a Proxy answering by name. */
    private fun buildPlaybackInfoArg(paramType: Class<*>, info: ClusterMediaInfo): Any? {
        if (!paramType.isInterface) return null
        val handler = InvocationHandler { _, method, _ ->
            when (method.name) {
                "toString" -> "ClusterPlaybackInfo(${info.title})"
                "hashCode" -> info.hashCode()
                "equals" -> false
                else -> clusterGetterValue(method.name, method.returnType, info)
            }
        }
        return Proxy.newProxyInstance(paramType.classLoader, arrayOf(paramType), handler)
    }

    /** Fill updateCurrentProgress / updateMediaSourceTypeList args by parameter type. */
    private fun buildArgs(method: Method, info: ClusterMediaInfo): Array<Any?>? {
        val args = arrayOfNulls<Any>(method.parameterCount)
        var numericSeen = 0
        for (i in method.parameterTypes.indices) {
            val type = method.parameterTypes[i]
            args[i] = when {
                type == Int::class.javaPrimitiveType || type == Int::class.java -> {
                    numericSeen++
                    // First numeric is position (seconds), second is duration (seconds).
                    if (numericSeen == 1) (info.positionMs / 1000L).toInt()
                    else (info.durationMs / 1000L).toInt()
                }
                type == Long::class.javaPrimitiveType || type == Long::class.java -> {
                    numericSeen++
                    if (numericSeen == 1) info.positionMs else info.durationMs
                }
                type == Boolean::class.javaPrimitiveType || type == Boolean::class.java -> info.playing
                type == String::class.java -> info.title
                type.isArray -> java.lang.reflect.Array.newInstance(type.componentType, 0)
                List::class.java.isAssignableFrom(type) -> emptyList<Any>()
                type.isInterface -> buildPlaybackInfoArg(type, info)
                else -> return null
            }
        }
        return args
    }
}
