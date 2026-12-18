package seeyuer.sayin.translation

import android.content.Context
import org.json.JSONObject

data class RefinementModel(
    val id: String,
    val displayName: String,
    val fileName: String,
    val artifact: GgufModel,
    val quantization: String,
    val contextLimit: Int,
    val repository: String,
    val revision: String,
    val downloadFile: String,
    val license: String,
    val templateRevision: String,
    val template: String,
) {
    fun request(
        system: String, user: String, outputLimit: Int, timeoutMillis: Int = 120_000,
    ): GgufRequest {
        val (encoded, literals) = RefinementOutput.protect(system, user)
        val instructions = if (literals.isEmpty()) system else {
            val example = literals.keys.first()
            "$system\n\n保留正文中像 $example 这样的字面量占位符，每个原样出现一次。"
        }
        return GgufRequest(
            segments = segments(instructions, encoded),
            contextLimit = contextLimit,
            outputLimit = outputLimit,
            timeoutMillis = timeoutMillis,
            protectedLiterals = literals,
            stopMarkers = when (template) {
                "qwen35", "lfm3-17b" -> listOf("<|im_end|>", "<|endoftext|>")
                "minicpm5" -> listOf("<|im_end|>", "</s>")
                "spark26-17b" -> listOf("<｜end▁of▁sentence｜>")
                "youtu-2b" -> listOf("<|end_of_text|>")
                "glm-edge-15b" -> listOf("<|endoftext|>", "<|user|>")
                else -> error("Unknown refinement template $template")
            },
        )
    }

    private fun segments(system: String, user: String): List<GgufSegment> {
        val (prefix, middle, suffix) = when (template) {
            "qwen35" -> chatMl(bos = "", nonThinking = "<think>\n\n</think>\n\n")
            "minicpm5" -> chatMl(bos = "<s>", nonThinking = "<think>\n\n</think>\n\n")
            "lfm3-17b" -> chatMl(bos = "<|startoftext|>", nonThinking = "<think></think>")
            "spark26-17b" -> Triple(
                "<｜start▁of▁sentence｜><|System|>\nyou are a helpful assistant.\n\n",
                "<｜end▁of▁sentence｜><｜start▁of▁sentence｜><|User|>",
                "<｜end▁of▁sentence｜><｜start▁of▁sentence｜><|Bot|></think>",
            )
            "youtu-2b" -> Triple("<|begin_of_text|>", "<|User|>", "<|Assistant|><think>\n\n</think>\n\n")
            "glm-edge-15b" -> Triple("<|system|>\n", "<|user|>\n", "<|assistant|>\n")
            else -> error("Unknown refinement template $template")
        }
        return listOf(
            GgufSegment(prefix, trusted = true),
            GgufSegment(system, trusted = false),
            GgufSegment(middle, trusted = true),
            GgufSegment(user, trusted = false),
            GgufSegment(suffix, trusted = true),
        )
    }

    private fun chatMl(bos: String, nonThinking: String) = Triple(
        "$bos<|im_start|>system\n",
        "<|im_end|>\n<|im_start|>user\n",
        "<|im_end|>\n<|im_start|>assistant\n$nonThinking",
    )
}

object RefinementCatalog {
    fun read(context: Context): List<RefinementModel> {
        val root = context.assets.open("refinement-artifacts.json").bufferedReader().use { JSONObject(it.readText()) }
        val models = root.getJSONArray("models")
        return List(models.length()) { index ->
            val item = models.getJSONObject(index)
            RefinementModel(
                item.getString("id"),
                item.getString("displayName"),
                item.getString("file"),
                GgufModel(item.getLong("bytes"), item.getString("sha256"), item.getString("architecture")),
                item.getString("quantization"),
                item.getInt("contextLimit"),
                item.getString("repository"),
                item.getString("revision"),
                item.getString("downloadFile"),
                item.getString("license"),
                item.getString("templateRevision"),
                item.getString("template"),
            )
        }
    }
}
