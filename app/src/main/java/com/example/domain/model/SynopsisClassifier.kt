package com.example.domain.model

object SynopsisClassifier {
    private val GENERATED_SYNOPSIS_REGEX = Regex(
        """^(?:A|An)\s+(?:\d{4}\s+)?(?:[a-z][a-z\s-]{0,40}\s+)?(?:TV anime|anime film|OVA|ONA|TV special|anime)(?:\s+from\s+.+?)?(?:,\s*\d+\s+episodes?|,\s*\d+\s*(?:hr\s+\d+\s*min|hr|min))?\.$"""
    )

    fun isGeneratedSynopsis(synopsis: String?): Boolean {
        val text = synopsis?.trim() ?: return false
        if (text.isEmpty() || '\n' in text) return false
        return GENERATED_SYNOPSIS_REGEX.matches(text)
    }
}
