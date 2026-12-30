package io.github.oungy.wordnest.domain.chat

// The API defaults to thinking if no preference is supplied. Always send a
// deliberate mode. Budgets are app ceilings, not a forecast of actual usage.
internal enum class Effort(val wire: String?, val budget: Int, val timeoutSeconds: Long) {
    Quick(null, 1024, 90),
    Low("low", 2048, 120),
    High("high", 4096, 180),
    Max("max", 8192, 240);

    companion object {
        fun available(id: String): Set<Effort> = when (id) {
            "deepseek-flash", "deepseek-v4-flash", "deepseek-v4-pro" -> entries.toSet()
            else -> setOf(Quick)
        }
    }
}

internal data class ModelInfo(
    val id: String,
    val supported: Set<Effort> = Effort.available(id),
    val maxOutputTokens: Int? = null,
)

internal data class TokenUsage(val completion: Int?, val reasoning: Int?, val safety: Int?)
