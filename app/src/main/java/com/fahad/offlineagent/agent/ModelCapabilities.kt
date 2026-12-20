package com.fahad.offlineagent.agent

import com.google.ai.edge.litertlm.ModelInfo
import java.io.File
import java.util.Locale

/**
 * What the *loaded model* can actually do. This is detected from the model file
 * itself (LiteRT-LM model info / GGUF metadata + projector), never from the file
 * name, so switching models immediately updates which input affordances the UI
 * offers.
 *
 * [vision] means "the model can accept an image on this device with this engine".
 * For GGUF that additionally requires a multimodal projector (mmproj) file, which
 * is the only way llama.cpp can feed pixels to the model.
 */
data class ModelCapabilities(
    val vision: Boolean = false,
    val audio: Boolean = false,
    /** Short human-readable explanation shown in Settings. */
    val detail: String = "Text only",
) {
    /** e.g. "Text · Vision". */
    val label: String
        get() = buildList {
            add("Text")
            if (vision) add("Vision")
            if (audio) add("Audio")
        }.joinToString(" · ")

    companion object {
        val TextOnly = ModelCapabilities()
    }
}

/** Inspects a model file/engine and reports what it supports. */
internal object CapabilityDetector {

    /**
     * LiteRT-LM exposes the truth directly: `ModelInfo.inputModalities()`.
     * Vision is only usable when the model also budgets vision tokens.
     */
    fun liteRt(file: File): ModelCapabilities = runCatching {
        ModelInfo.from(file.absolutePath).use { info ->
            val modalities = info.inputModalities()
            val vision = modalities.vision && info.maxVisionTokenBudget() > 0
            val audio = modalities.audio
            val parts = buildList {
                add("text")
                if (modalities.vision) add("vision")
                if (modalities.audio) add("audio")
                if (modalities.video) add("video")
            }
            ModelCapabilities(
                vision = vision,
                audio = audio,
                detail = "LiteRT-LM supports ${parts.joinToString(", ")}",
            )
        }
    }.getOrElse {
        ModelCapabilities(detail = "Text only (model info unavailable)")
    }

    /**
     * GGUF has no single capability flag. We look at the architecture and the
     * multimodal metadata keys llama.cpp writes, then require an attached
     * projector for [ModelCapabilities.vision] because the JNI wrapper only
     * accepts images through `mmproj_fd` + `image_fds`.
     */
    fun gguf(metadata: Map<*, *>?, hasProjector: Boolean): ModelCapabilities {
        val flat = flatten(metadata)
        val arch = flat["general.architecture"]?.toString()?.lowercase(Locale.US).orEmpty()
        val visionArch = arch in VISION_ARCHES
        val visionKeys = flat.keys.any { key ->
            val k = key.lowercase(Locale.US)
            k.startsWith("clip.") || k.startsWith("llava.") || k.startsWith("mmproj.") ||
                k.startsWith("qwen2vl.") || k.startsWith("mllama.") || k.startsWith("pixtral.") ||
                k.contains("vision_encoder") || k.contains("vision_tower")
        }
        val audioKeys = flat.keys.any { key ->
            val k = key.lowercase(Locale.US)
            k.startsWith("whisper.") || k.contains("audio_encoder") || k.contains("audio_tower")
        }
        val looksMultimodal = visionArch || visionKeys

        val detail = when {
            hasProjector -> "GGUF with vision projector (mmproj) loaded"
            looksMultimodal && audioKeys -> "Multimodal GGUF detected — add its mmproj projector to enable images"
            looksMultimodal -> "Vision GGUF detected — add its mmproj projector to enable images"
            else -> "Text only"
        }

        return ModelCapabilities(
            vision = hasProjector,
            // The bundled llama.cpp wrapper exposes no audio input path for GGUF,
            // so audio stays disabled even when the file mentions an audio tower.
            audio = false,
            detail = detail,
        )
    }

    private fun flatten(source: Map<*, *>?, depth: Int = 0): Map<String, Any?> {
        if (source == null || depth > 3) return emptyMap()
        val out = LinkedHashMap<String, Any?>()
        for ((key, value) in source) {
            val name = key?.toString() ?: continue
            if (value is Map<*, *> && name == "metadata") {
                out.putAll(flatten(value, depth + 1))
            } else {
                out[name] = value
            }
        }
        return out
    }

    private val VISION_ARCHES = setOf(
        "clip", "llava", "qwen2vl", "qwen2.5vl", "qwen25vl", "minicpmv",
        "mllama", "pixtral", "gemma3", "gemma3n", "smolvlm", "internvl", "idefics",
    )
}
