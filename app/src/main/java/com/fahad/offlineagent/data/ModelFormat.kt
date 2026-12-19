package com.fahad.offlineagent.data

/**
 * Which on-device inference engine a model file belongs to. Both slots can be
 * installed at the same time; [SettingsStore] remembers which one is active.
 */
enum class ModelFormat(val label: String, val extension: String, val fileName: String) {
    LiteRtLm("LiteRT-LM", ".litertlm", "model.litertlm"),
    Gguf("GGUF", ".gguf", "model.gguf"),
}
