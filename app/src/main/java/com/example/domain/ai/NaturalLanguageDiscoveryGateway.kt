package com.example.domain.ai

import com.example.domain.model.AnimeDetail
import com.example.domain.model.CatalogFacets
import com.example.domain.model.FilterCriteria
import com.example.domain.model.UserPreferences

/**
 * Future-ready port for backend-proxied Gemini natural-language anime discovery.
 *
 * Milestone 1 operates strictly offline without invoking external LLM APIs or
 * bundling API keys in the Android binary. A future Milestone 2 implementation
 * will translate descriptive requests (mood, atmosphere, story parallels) into
 * grounded [FilterCriteria] and candidate IDs from the local Room catalog.
 */
data class DiscoveryInterpretation(
    val suggestedCriteria: FilterCriteria,
    val candidateSeedIds: List<Int> = emptyList(),
    val editorialRationale: String? = null
)

interface NaturalLanguageDiscoveryGateway {
    suspend fun interpretNaturalLanguageQuery(
        query: String,
        availableFacets: CatalogFacets
    ): DiscoveryInterpretation

    suspend fun explainRecommendation(
        anime: AnimeDetail,
        userPreferences: UserPreferences
    ): String?
}
