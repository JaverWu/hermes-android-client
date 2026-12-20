package com.hermes.chat.ui

/** Keep fences inside a block quote or indented list with the markdown engine. */
internal data class Section(val text: String, val language: String? = null)
internal fun replySections(text: String): List<Section> {
    if (!text.contains("```")) return listOf(Section(text))
    val result = mutableListOf<Section>()
    val buffer = StringBuilder()
    var language: String? = null
    fun flush() {
        val value = buffer.toString().trimEnd('\n')
        if (value.isNotBlank()) result.add(Section(value, language))
        buffer.clear()
    }
    for (line in text.lineSequence()) {
        when {
            language == null && line.startsWith("```") && !line.drop(3).contains('`') -> {
                flush()
                language = line.drop(3).trim().take(36)
            }
            language != null && line.trimEnd() == "```" -> { flush(); language = null }
            else -> buffer.appendLine(line)
        }
    }
    // Unclosed fences are safer to leave to CommonMark.
    if (language != null) return listOf(Section(text))
    flush()
    return result.ifEmpty { listOf(Section(text)) }
}
