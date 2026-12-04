package seeyuer.sayin.config

import android.content.Context
import java.io.File
import java.security.KeyStore

private val retiredFiles = mapOf(
    "cloud-asr.bin" to "sayin.cloud.asr.v1",
    "polish-config.bin" to "sayin.ai.polish.v1",
    "azure-translation.bin" to "sayin.translation.azure.v1",
    "google-translation.bin" to "sayin.translation.google.v1",
    "phrases.bin" to "sayin.phrases.v1",
)

private val retiredPreferences = mapOf(
    "appearance" to setOf("mode"),
    "polish" to setOf("target_language", "app_rules", "app_rules_map", "custom_rewrite", "hotwords",
        "streaming_preview", "auto", "auto_fingerprint"),
    "presentation" to setOf(
        "keep_awake", "draft_tools", "quick_draft_tools", "draft_tool_side", "quick_draft_tool_side",
        "page_draft_header_items", "quick_draft_header_items", "page_draft_line_break", "quick_draft_line_break",
        "draft_text_scale", "quick_draft_text_scale", "draft_line_spacing", "quick_draft_line_spacing",
        "draft_text_alignment", "quick_draft_text_alignment", "draft_paragraph_spacing", "quick_draft_paragraph_spacing",
        "draft_mixed_script_spacing", "quick_draft_mixed_script_spacing",
        "input_source", "voice_source", "recognition_model", "continuous_dictation", "local_silence_millis",
        "auto_send", "auto_send_seconds", "app_send_policies", "translation_model", "translation_direction",
        "cloud_translation", "cloud_translation_provider", "cloud_translation_direction", "cloud_translation_account",
        "cloud_translation_tencent_direction", "cloud_translation_tencent_account",
        "cloud_translation_bilibili_direction", "cloud_translation_bilibili_account",
        "cloud_translation_azure_direction", "cloud_translation_azure_account",
        "cloud_translation_google_direction", "cloud_translation_google_account",
        "quick_ball_size", "quick_ball_alpha", "quick_ball_double", "quick_ball_bg", "quick_ball_fg",
        "quick_ball_peek", "quick_ball_icon", "quick_ball_keep_icon", "quick_ball_hidden_apps",
    ),
)

/** Only called after the new configuration file has been authenticated with its own key. */
internal fun clearRetiredConfiguration(context: Context): Boolean {
    var success = true
    for ((name, keys) in retiredPreferences) {
        val removed = runCatching {
            val preferences = context.getSharedPreferences(name, Context.MODE_PRIVATE)
            val present = keys.filter(preferences::contains)
            present.isEmpty() || preferences.edit().apply { present.forEach(::remove) }.commit()
        }.getOrDefault(false)
        if (!removed) success = false
    }
    val keystore = runCatching { KeyStore.getInstance("AndroidKeyStore").apply { load(null) } }.getOrNull()
    for ((name, alias) in retiredFiles) {
        val removed = runCatching {
            for (suffix in listOf("", ".bak", ".new")) {
                val file = File(context.noBackupFilesDir, name + suffix)
                if (file.exists() && !file.delete()) success = false
            }
            if (keystore == null) false
            else {
                if (keystore.containsAlias(alias)) keystore.deleteEntry(alias)
                !keystore.containsAlias(alias)
            }
        }.getOrDefault(false)
        if (!removed) success = false
    }
    return success
}
