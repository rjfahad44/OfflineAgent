package com.fahad.offlineagent.data

/**
 * Curated, ready-to-download models. Every entry is a non-gated public
 * repository with a verified direct file URL, so a single tap downloads and
 * activates it without leaving the app or signing in anywhere.
 *
 * Keep filenames identical to the Hugging Face repo file name: [ModelStore]
 * names downloaded models after that file name, which lets the UI recognise an
 * already-installed catalog model.
 */
data class RecommendedModel(
    val id: String,
    val name: String,
    val description: String,
    val format: ModelFormat,
    val fileName: String,
    val url: String,
    val sizeBytes: Long,
    /** Short badges shown on the card, e.g. "Recommended", "Fastest". */
    val tags: List<String>,
) {
    val sizeText: String get() = ModelStore.humanSize(sizeBytes)
}

object ModelCatalog {
    val recommended: List<RecommendedModel> = listOf(
        RecommendedModel(
            id = "qwen2.5-1.5b-litert",
            name = "Qwen2.5 1.5B Instruct",
            description = "Best all-round LiteRT-LM model. Strong answers, tool use and multilingual chat (English, Bangla, Banglish).",
            format = ModelFormat.LiteRtLm,
            fileName = "Qwen2.5-1.5B-Instruct_multi-prefill-seq_q8_ekv4096.litertlm",
            url = "https://huggingface.co/litert-community/Qwen2.5-1.5B-Instruct/resolve/main/Qwen2.5-1.5B-Instruct_multi-prefill-seq_q8_ekv4096.litertlm",
            sizeBytes = 1_597_922_856L,
            tags = listOf("Recommended", "LiteRT-LM"),
        ),
        RecommendedModel(
            id = "qwen3-0.6b-gguf",
            name = "Qwen3 0.6B",
            description = "Tiny, very fast GGUF model. Great for quick replies and low-RAM phones.",
            format = ModelFormat.Gguf,
            fileName = "Qwen3-0.6B-Q4_K_M.gguf",
            url = "https://huggingface.co/unsloth/Qwen3-0.6B-GGUF/resolve/main/Qwen3-0.6B-Q4_K_M.gguf",
            sizeBytes = 396_705_472L,
            tags = listOf("Fastest", "Smallest"),
        ),
        RecommendedModel(
            id = "smollm2-360m-gguf",
            name = "SmolLM2 360M Instruct",
            description = "The lightest option. Good for simple questions, notes and device actions.",
            format = ModelFormat.Gguf,
            fileName = "SmolLM2-360M-Instruct-Q4_K_M.gguf",
            url = "https://huggingface.co/bartowski/SmolLM2-360M-Instruct-GGUF/resolve/main/SmolLM2-360M-Instruct-Q4_K_M.gguf",
            sizeBytes = 270_590_880L,
            tags = listOf("Lightweight"),
        ),
        RecommendedModel(
            id = "llama3.2-1b-gguf",
            name = "Llama 3.2 1B Instruct",
            description = "Well-rounded 1B GGUF model with solid reasoning and instruction following.",
            format = ModelFormat.Gguf,
            fileName = "Llama-3.2-1B-Instruct-Q4_K_M.gguf",
            url = "https://huggingface.co/bartowski/Llama-3.2-1B-Instruct-GGUF/resolve/main/Llama-3.2-1B-Instruct-Q4_K_M.gguf",
            sizeBytes = 807_694_464L,
            tags = listOf("Balanced"),
        ),
        RecommendedModel(
            id = "gemma3-1b-gguf",
            name = "Gemma 3 1B Instruct",
            description = "Compact Google Gemma model with strong writing and multilingual ability.",
            format = ModelFormat.Gguf,
            fileName = "gemma-3-1b-it-Q4_K_M.gguf",
            url = "https://huggingface.co/ggml-org/gemma-3-1b-it-GGUF/resolve/main/gemma-3-1b-it-Q4_K_M.gguf",
            sizeBytes = 806_058_240L,
            tags = listOf("Balanced"),
        ),
        RecommendedModel(
            id = "qwen2.5-1.5b-gguf",
            name = "Qwen2.5 1.5B Instruct",
            description = "Higher-quality GGUF option with strong multilingual and coding answers.",
            format = ModelFormat.Gguf,
            fileName = "Qwen2.5-1.5B-Instruct-Q4_K_M.gguf",
            url = "https://huggingface.co/bartowski/Qwen2.5-1.5B-Instruct-GGUF/resolve/main/Qwen2.5-1.5B-Instruct-Q4_K_M.gguf",
            sizeBytes = 986_048_768L,
            tags = listOf("Quality"),
        ),
    )
}
