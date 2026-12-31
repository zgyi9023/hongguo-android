// SPDX-License-Identifier: GPL-3.0-only
package com.hongguo.android

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import androidx.core.content.edit
import com.hongguo.tv.TvMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * 背景音压低: user-facing mode. Keys are persisted in SharedPreferences; never rename.
 *
 * [AI] is the DeepFilterNet3 tier. The spike (see VALIDATION.md) found the model itself is
 * MIT/Apache-2.0 dual-licensed and ~8.5 MB, but every Android runtime route breaks the
 * under-4 MB single-package promise (full ONNX Runtime arm64 .so alone is 16 MB+, the mobile
 * package is ~3.2 MB per ABI before arm32/x86_64, and the bare ONNX graphs still need a
 * hand-written STFT/ERB front end, mono 48 kHz resampling and ~40 ms latency compensation).
 * Until a runtime fits, [AI] honestly resolves to the strong DSP tier and the UI says so;
 * it never pretends a model ran. Demucs weights are research-only and are not used.
 */
enum class BackgroundDuckingMode(val key: String, val label: String) {
    OFF("off", "关"),
    AUTO("auto", "自动"),
    WEAK("weak", "弱"),
    STRONG("strong", "强"),
    AI("ai", "AI增强");

    companion object {
        fun fromKey(key: String?): BackgroundDuckingMode =
            entries.firstOrNull { it.key == key } ?: AUTO
    }
}

/** The tier actually applied to the audio chain after auto/device resolution. */
internal enum class BackgroundDuckingTier { OFF, WEAK, STRONG, AI }

internal data class BackgroundDuckingResolution(
    val tier: BackgroundDuckingTier,
    /** True when the user asked for (or auto would pick) AI but it fell back to DSP. */
    val aiDegraded: Boolean,
)

/**
 * Auto rule: TV / car / low-performance devices get the gentle DSP tier (weakest CPU and
 * speaker headroom, fewest artifacts); high-performance phones get AI when a model is
 * available, otherwise the strong DSP tier. Explicit weak/strong choices are honoured on
 * every form factor; explicit AI falls back to strong DSP while no model ships.
 */
internal fun resolveBackgroundDucking(
    mode: BackgroundDuckingMode,
    bigScreen: Boolean,
    highPerformance: Boolean,
    aiAvailable: Boolean = BackgroundDucking.AI_AVAILABLE,
): BackgroundDuckingResolution = when (mode) {
    BackgroundDuckingMode.OFF -> BackgroundDuckingResolution(BackgroundDuckingTier.OFF, false)
    BackgroundDuckingMode.WEAK -> BackgroundDuckingResolution(BackgroundDuckingTier.WEAK, false)
    BackgroundDuckingMode.STRONG -> BackgroundDuckingResolution(BackgroundDuckingTier.STRONG, false)
    BackgroundDuckingMode.AI ->
        if (aiAvailable) BackgroundDuckingResolution(BackgroundDuckingTier.AI, false)
        else BackgroundDuckingResolution(BackgroundDuckingTier.STRONG, true)
    // .15 auto-picked STRONG on high-performance phones and the user reported the phone
    // went effectively silent (and stayed silent after switching off, because the
    // processor stayed in the chain). Auto is WEAK everywhere until the strong tier is
    // verified on real hardware; explicit STRONG/AI choices still get the strong tier.
    BackgroundDuckingMode.AUTO ->
        BackgroundDuckingResolution(BackgroundDuckingTier.WEAK, false)
}

/** DSP parameters per tier; identity values make the STFT chain transparent. */
internal data class BackgroundDuckingParams(
    val sideGain: Float,
    val midFloor: Float,
    val centerPower: Float,
    val dialogueLift: Float,
    val backgroundAlpha: Float,
) {
    companion object {
        val IDENTITY = BackgroundDuckingParams(1f, 1f, 0f, 1f, 0f)
        // .16 gentler than the .15 prototype tuning: higher floors and side gain plus a
        // dialogue lift keep overall loudness close to the unprocessed mix, so ducking
        // can never read as "no sound" on a phone speaker. Background still drops
        // several dB in pauses; see BackgroundDuckingProcessorTest.
        val WEAK = BackgroundDuckingParams(0.55f, 0.50f, 1.0f, 1.10f, 0.8f)
        // .17: strong pulled further from weak now that the background tracker
        // actually learns sustained BGM (see processor).
        // .21: user reported AI/strong went completely silent after playing a
        // while. Effective speech-band alpha was 1.5*0.7=1.05 > 1, so once the
        // background estimate caught up with sustained dialogue+music (no gaps
        // for it to decay in), the Wiener term pinned at 0 and every bin sat on
        // its floor: speech 0.32*1.24 lift ~= -8 dB, bass floor 0.08 ~= -22 dB.
        // Floors raised and the processor now floors the Wiener term per band
        // (speech 0.35) plus caps/decays the estimate, so worst-case sustained
        // dialogue stays around -3 dB instead of collapsing; BGM in pauses is
        // still ducked via bass/side/centre terms. See long-run regression test.
        val STRONG = BackgroundDuckingParams(0.36f, 0.38f, 1.6f, 1.24f, 1.5f)

        fun forTier(tier: BackgroundDuckingTier): BackgroundDuckingParams = when (tier) {
            BackgroundDuckingTier.OFF -> IDENTITY
            BackgroundDuckingTier.WEAK -> WEAK
            // AI resolves to STRONG until a model ships; keep the mapping total anyway.
            BackgroundDuckingTier.STRONG, BackgroundDuckingTier.AI -> STRONG
        }
    }
}

/**
 * Process-wide setting shared by the phone UI, TV/car UI and every player's audio chain.
 * The processor reads [tier] on the playback thread; writes happen on the main thread.
 */
internal object BackgroundDucking {
    /** Flips only when an on-device model actually ships and is verified effective. */
    const val AI_AVAILABLE = false

    private const val PREF_KEY = "background_ducking_mode"

    private val mutableMode = MutableStateFlow(BackgroundDuckingMode.AUTO)
    val mode: StateFlow<BackgroundDuckingMode> = mutableMode

    private val mutableResolution = MutableStateFlow(
        BackgroundDuckingResolution(BackgroundDuckingTier.WEAK, false),
    )
    val resolution: StateFlow<BackgroundDuckingResolution> = mutableResolution

    @Volatile
    var tier: BackgroundDuckingTier = BackgroundDuckingTier.WEAK
        private set

    @Volatile
    private var initialized = false

    @Volatile
    private var bigScreen = false

    @Volatile
    private var highPerformance = false

    /** Idempotent; safe to call from player creation before any UI exists. */
    fun initialize(context: Context) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            val app = context.applicationContext
            val capabilities = TvMode.capabilities(app)
            bigScreen = capabilities.isTelevision || capabilities.isCar
            highPerformance = isHighPerformance(app)
            val stored = app.getSharedPreferences(ThemePreferences.FILE, Context.MODE_PRIVATE)
                .getString(PREF_KEY, null)
            mutableMode.value = BackgroundDuckingMode.fromKey(stored)
            publish()
            initialized = true
        }
    }

    fun setMode(context: Context, mode: BackgroundDuckingMode) {
        initialize(context)
        context.applicationContext
            .getSharedPreferences(ThemePreferences.FILE, Context.MODE_PRIVATE)
            .edit { putString(PREF_KEY, mode.key) }
        mutableMode.value = mode
        publish()
    }

    private fun publish() {
        val resolved = resolveBackgroundDucking(mutableMode.value, bigScreen, highPerformance)
        mutableResolution.value = resolved
        tier = resolved.tier
    }

    /**
     * High-performance phone gate for the AI/strong auto tier: 64-bit, at least 8 cores and
     * 6 GiB RAM. TV boxes (e.g. MT9662) and car head units (e.g. ECARX 820A) are excluded by
     * the big-screen check in [resolveBackgroundDucking] regardless of these numbers.
     */
    private fun isHighPerformance(context: Context): Boolean {
        if (Build.SUPPORTED_64_BIT_ABIS.isEmpty()) return false
        if (Runtime.getRuntime().availableProcessors() < 8) return false
        val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            ?: return false
        val memory = ActivityManager.MemoryInfo()
        activityManager.getMemoryInfo(memory)
        return memory.totalMem >= 6L * 1024 * 1024 * 1024
    }
}
