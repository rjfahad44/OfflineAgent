package com.fahad.offlineagent.data

/**
 * Which on-device inference engine a model file belongs to. Many models can be
 * added at the same time; [SettingsStore] remembers which one is active.
 * [fileName] is the legacy fixed file name migrated from older installs.
 */
enum class ModelFormat(val label: String, val extension: String, val fileName: String) {
    LiteRtLm("LiteRT-LM", ".litertlm", "model.litertlm"),
    Gguf("GGUF", ".gguf", "model.gguf"),
}
