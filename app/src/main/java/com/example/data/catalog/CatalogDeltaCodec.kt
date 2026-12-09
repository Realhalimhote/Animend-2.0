package com.example.data.catalog

import android.util.JsonWriter
import java.io.StringWriter

/**
 * Deterministic encoder for creating schema-compliant AniMend catalog delta packages
 * (`animend-catalog-delta` v1) with canonical `payloadSha256`.
 */
object CatalogDeltaCodec {

    fun computePayloadSha256(operations: CatalogDeltaOperations): String {
        val digester = SectionedDeltaDigester()
        operations.inserts.forEach { digester.updateInsert(it) }
        operations.patches.forEach { digester.updatePatch(it) }
        operations.deactivations.forEach { digester.updateDeactivation(it) }
        operations.relations.forEach { digester.updateRelation(it) }
        return digester.computePayloadSha256()
    }

    fun encode(
        packageId: String,
        packageVersion: Int,
        requiredBaseCatalogVersion: Int,
        targetCatalogVersion: Int,
        minCompatibleAppVersionCode: Int,
        releaseNotes: String = "",
        operations: CatalogDeltaOperations,
        overridePayloadSha256: String? = null,
        overrideCounts: CatalogDeltaCounts? = null
    ): String {
        val counts = overrideCounts ?: CatalogDeltaCounts(
            inserts = operations.inserts.size,
            patches = operations.patches.size,
            deactivations = operations.deactivations.size,
            relations = operations.relations.size
        )
        val sha256 = overridePayloadSha256 ?: computePayloadSha256(operations)

        val out = StringWriter(4096)
        JsonWriter(out).use { writer ->
            writer.setIndent("  ")
            writer.beginObject()
            writer.name("manifest").beginObject()
            writer.name("format").value(CatalogDeltaManifest.FORMAT_ID)
            writer.name("formatVersion").value(CatalogDeltaManifest.CURRENT_FORMAT_VERSION)
            writer.name("packageId").value(packageId)
            writer.name("packageVersion").value(packageVersion)
            writer.name("requiredBaseCatalogVersion").value(requiredBaseCatalogVersion)
            writer.name("targetCatalogVersion").value(targetCatalogVersion)
            writer.name("minCompatibleAppVersionCode").value(minCompatibleAppVersionCode)
            writer.name("payloadSha256").value(sha256)
            writer.name("counts").beginObject()
            writer.name("inserts").value(counts.inserts)
            writer.name("patches").value(counts.patches)
            writer.name("deactivations").value(counts.deactivations)
            writer.name("relations").value(counts.relations)
            writer.endObject()
            writer.name("releaseNotes").value(releaseNotes)
            writer.endObject()

            writer.name("operations").beginObject()
            writer.name("inserts").beginArray()
            operations.inserts.forEach { writeInsert(writer, it) }
            writer.endArray()

            writer.name("patches").beginArray()
            operations.patches.forEach { writePatch(writer, it) }
            writer.endArray()

            writer.name("deactivations").beginArray()
            operations.deactivations.forEach { writeDeactivation(writer, it) }
            writer.endArray()

            writer.name("relations").beginArray()
            operations.relations.forEach { writeRelation(writer, it) }
            writer.endArray()
            writer.endObject()

            writer.endObject()
        }
        return out.toString()
    }

    private fun writeInsert(writer: JsonWriter, r: AnimeInsertRecord) {
        writer.beginObject()
        writer.name("animeId").value(r.animeId)
        writer.name("title").value(r.title)
        writer.writeNullableString("englishTitle", r.englishTitle)
        writer.writeNullableString("japaneseTitle", r.japaneseTitle)
        writer.writeNullableString("synopsis", r.synopsis)
        writer.writeNullableString("type", r.type)
        writer.writeNullableString("source", r.source)
        writer.writeNullableInt("episodes", r.episodes)
        writer.writeNullableString("status", r.status)
        writer.writeNullableString("duration", r.duration)
        writer.writeNullableString("rating", r.rating)
        writer.writeNullableInt("year", r.year)
        writer.writeNullableString("season", r.season)
        writer.writeNullableDouble("score", r.score)
        writer.writeNullableInt("scoredBy", r.scoredBy)
        writer.writeNullableInt("members", r.members)
        writer.writeNullableInt("favorites", r.favorites)
        writer.writeNullableInt("rank", r.rank)
        writer.writeNullableInt("popularity", r.popularity)
        writer.writeStringList("genres", r.genres)
        writer.writeStringList("themes", r.themes)
        writer.writeStringList("demographics", r.demographics)
        writer.writeStringList("studios", r.studios)
        writer.writeNullableString("coverUrl", r.coverUrl)
        writer.writeNullableString("franchiseId", r.franchiseId)
        writer.writeNullableInt("installmentOrder", r.installmentOrder)
        writer.name("isActive").value(r.isActive)
        writer.writeNullableInt("supersededByAnimeId", r.supersededByAnimeId)
        writer.writeNullableString("metadataSource", r.metadataSource)
        writer.writeNullableLong("metadataUpdatedAt", r.metadataUpdatedAt)
        writer.endObject()
    }

    private fun writePatch(writer: JsonWriter, p: AnimePatchRecord) {
        writer.beginObject()
        writer.name("animeId").value(p.animeId)
        if (p.title is FieldPatch.Set) writer.name("title").value(p.title.value)
        if (p.englishTitle is FieldPatch.Set) writer.writeNullableString("englishTitle", p.englishTitle.value)
        if (p.japaneseTitle is FieldPatch.Set) writer.writeNullableString("japaneseTitle", p.japaneseTitle.value)
        if (p.synopsis is FieldPatch.Set) writer.writeNullableString("synopsis", p.synopsis.value)
        if (p.type is FieldPatch.Set) writer.writeNullableString("type", p.type.value)
        if (p.source is FieldPatch.Set) writer.writeNullableString("source", p.source.value)
        if (p.episodes is FieldPatch.Set) writer.writeNullableInt("episodes", p.episodes.value)
        if (p.status is FieldPatch.Set) writer.writeNullableString("status", p.status.value)
        if (p.duration is FieldPatch.Set) writer.writeNullableString("duration", p.duration.value)
        if (p.rating is FieldPatch.Set) writer.writeNullableString("rating", p.rating.value)
        if (p.year is FieldPatch.Set) writer.writeNullableInt("year", p.year.value)
        if (p.season is FieldPatch.Set) writer.writeNullableString("season", p.season.value)
        if (p.score is FieldPatch.Set) writer.writeNullableDouble("score", p.score.value)
        if (p.scoredBy is FieldPatch.Set) writer.writeNullableInt("scoredBy", p.scoredBy.value)
        if (p.members is FieldPatch.Set) writer.writeNullableInt("members", p.members.value)
        if (p.favorites is FieldPatch.Set) writer.writeNullableInt("favorites", p.favorites.value)
        if (p.rank is FieldPatch.Set) writer.writeNullableInt("rank", p.rank.value)
        if (p.popularity is FieldPatch.Set) writer.writeNullableInt("popularity", p.popularity.value)
        if (p.genres is FieldPatch.Set) writer.writeStringList("genres", p.genres.value)
        if (p.themes is FieldPatch.Set) writer.writeStringList("themes", p.themes.value)
        if (p.demographics is FieldPatch.Set) writer.writeStringList("demographics", p.demographics.value)
        if (p.studios is FieldPatch.Set) writer.writeStringList("studios", p.studios.value)
        if (p.coverUrl is FieldPatch.Set) writer.writeNullableString("coverUrl", p.coverUrl.value)
        if (p.franchiseId is FieldPatch.Set) writer.writeNullableString("franchiseId", p.franchiseId.value)
        if (p.installmentOrder is FieldPatch.Set) writer.writeNullableInt("installmentOrder", p.installmentOrder.value)
        if (p.isActive is FieldPatch.Set) writer.name("isActive").value(p.isActive.value)
        if (p.supersededByAnimeId is FieldPatch.Set) writer.writeNullableInt("supersededByAnimeId", p.supersededByAnimeId.value)
        if (p.metadataSource is FieldPatch.Set) writer.writeNullableString("metadataSource", p.metadataSource.value)
        if (p.metadataUpdatedAt is FieldPatch.Set) writer.writeNullableLong("metadataUpdatedAt", p.metadataUpdatedAt.value)
        writer.endObject()
    }

    private fun writeDeactivation(writer: JsonWriter, d: AnimeDeactivationRecord) {
        writer.beginObject()
        writer.name("animeId").value(d.animeId)
        if (d.supersededByAnimeId is FieldPatch.Set) writer.writeNullableInt("supersededByAnimeId", d.supersededByAnimeId.value)
        if (d.metadataSource is FieldPatch.Set) writer.writeNullableString("metadataSource", d.metadataSource.value)
        if (d.metadataUpdatedAt is FieldPatch.Set) writer.writeNullableLong("metadataUpdatedAt", d.metadataUpdatedAt.value)
        writer.endObject()
    }

    private fun writeRelation(writer: JsonWriter, r: AnimeRelationUpsertRecord) {
        writer.beginObject()
        writer.name("sourceAnimeId").value(r.sourceAnimeId)
        writer.name("targetAnimeId").value(r.targetAnimeId)
        writer.name("relationType").value(r.relationType.name)
        writer.writeNullableString("franchiseId", r.franchiseId)
        writer.writeNullableInt("relationOrder", r.relationOrder)
        writer.name("metadataSource").value(r.metadataSource)
        writer.name("metadataUpdatedAt").value(r.metadataUpdatedAt)
        writer.endObject()
    }

    private fun JsonWriter.writeNullableString(name: String, value: String?) {
        name(name)
        if (value == null) nullValue() else value(value)
    }

    private fun JsonWriter.writeNullableInt(name: String, value: Int?) {
        name(name)
        if (value == null) nullValue() else value(value)
    }

    private fun JsonWriter.writeNullableLong(name: String, value: Long?) {
        name(name)
        if (value == null) nullValue() else value(value)
    }

    private fun JsonWriter.writeNullableDouble(name: String, value: Double?) {
        name(name)
        if (value == null) nullValue() else value(value)
    }

    private fun JsonWriter.writeStringList(name: String, values: List<String>) {
        name(name).beginArray()
        values.forEach { value(it) }
        endArray()
    }
}
