package com.example.data.catalog.remote

import android.util.JsonReader
import android.util.JsonToken
import android.util.JsonWriter
import com.example.data.catalog.CatalogDeltaManifest
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.io.StringWriter
import java.util.Locale

sealed interface ManifestParseResult {
    data class Valid(val manifest: RemoteCatalogManifest) : ManifestParseResult
    data class Invalid(val failure: CatalogUpdateFailure) : ManifestParseResult
}

internal class RemoteManifestException(
    val failure: CatalogUpdateFailure
) : IllegalArgumentException(failure.message)

/**
 * Strict streaming parser and validator for [RemoteCatalogManifest] (`animend-catalog-manifest` v1).
 */
object RemoteCatalogManifestParser {

    private val SHA256_REGEX = Regex("^[0-9a-fA-F]{64}$")

    fun parse(
        inputStream: InputStream,
        allowLoopbackHttpForTesting: Boolean = false
    ): ManifestParseResult {
        return try {
            val manifest = JsonReader(InputStreamReader(inputStream, Charsets.UTF_8)).use { reader ->
                if (reader.peek() != JsonToken.BEGIN_OBJECT) {
                    throw RemoteManifestException(
                        CatalogUpdateFailure.InvalidPackageMetadata(
                            "Remote manifest root must be a JSON object."
                        )
                    )
                }
                val parsed = readRoot(reader, allowLoopbackHttpForTesting)
                if (reader.peek() != JsonToken.END_DOCUMENT) {
                    throw RemoteManifestException(
                        CatalogUpdateFailure.InvalidPackageMetadata(
                            "Unexpected trailing JSON content in remote manifest."
                        )
                    )
                }
                parsed
            }
            ManifestParseResult.Valid(manifest)
        } catch (e: RemoteManifestException) {
            ManifestParseResult.Invalid(e.failure)
        } catch (e: Exception) {
            when (e) {
                is EOFException,
                is IOException,
                is IllegalStateException,
                is NumberFormatException -> ManifestParseResult.Invalid(
                    CatalogUpdateFailure.InvalidPackageMetadata(
                        "Malformed remote manifest JSON: ${e.message ?: e.javaClass.simpleName}"
                    )
                )
                else -> throw e
            }
        }
    }

    fun parseJsonString(
        json: String,
        allowLoopbackHttpForTesting: Boolean = false
    ): ManifestParseResult {
        return parse(json.byteInputStream(Charsets.UTF_8), allowLoopbackHttpForTesting)
    }

    private fun readRoot(
        reader: JsonReader,
        allowLoopbackHttpForTesting: Boolean
    ): RemoteCatalogManifest {
        var format: String? = null
        var manifestVersion: Int? = null
        var latestCatalogSequence: Int? = null
        var publishedAt: String? = null
        var releaseTag: String? = null
        var notes = ""
        var packages: List<RemoteDeltaPackageDescriptor>? = null

        reader.beginObject()
        while (reader.hasNext()) {
            when (val key = reader.nextName()) {
                "format" -> format = readRequiredNonBlankString(reader, "format")
                "manifestVersion" -> manifestVersion = readRequiredInt(reader, "manifestVersion")
                "latestCatalogSequence" -> latestCatalogSequence = readRequiredInt(reader, "latestCatalogSequence")
                "publishedAt" -> publishedAt = readNullableNonBlankString(reader, "publishedAt")
                "releaseTag" -> releaseTag = readNullableNonBlankString(reader, "releaseTag")
                "notes" -> notes = readNullableStringAllowEmpty(reader, "notes").orEmpty()
                "packages" -> packages = readPackages(reader, allowLoopbackHttpForTesting)
                else -> throw RemoteManifestException(
                    CatalogUpdateFailure.InvalidPackageMetadata(
                        "Unknown field '$key' in remote manifest."
                    )
                )
            }
        }
        reader.endObject()

        if (format != RemoteCatalogManifest.FORMAT_ID) {
            throw RemoteManifestException(
                CatalogUpdateFailure.UnsupportedManifest(
                    "Unsupported remote manifest format '$format'."
                )
            )
        }
        val resolvedVersion = manifestVersion ?: throw RemoteManifestException(
            CatalogUpdateFailure.InvalidPackageMetadata("Remote manifest 'manifestVersion' is required.")
        )
        if (resolvedVersion != RemoteCatalogManifest.CURRENT_MANIFEST_VERSION) {
            throw RemoteManifestException(
                CatalogUpdateFailure.UnsupportedManifest(
                    "Unsupported remote manifestVersion '$resolvedVersion'."
                )
            )
        }
        val latestSeq = latestCatalogSequence ?: throw RemoteManifestException(
            CatalogUpdateFailure.InvalidPackageMetadata("Remote manifest 'latestCatalogSequence' is required.")
        )
        if (latestSeq < 1) {
            throw RemoteManifestException(
                CatalogUpdateFailure.InvalidPackageMetadata(
                    "Remote manifest 'latestCatalogSequence' must be >= 1, got $latestSeq."
                )
            )
        }
        val resolvedPackages = packages ?: throw RemoteManifestException(
            CatalogUpdateFailure.InvalidPackageMetadata("Remote manifest 'packages' array is required.")
        )

        val seenPackageVersions = HashSet<Pair<String, Int>>(resolvedPackages.size)
        val seenBaseSequences = HashSet<Int>(resolvedPackages.size)
        for (pkg in resolvedPackages) {
            if (pkg.targetSequence > latestSeq) {
                throw RemoteManifestException(
                    CatalogUpdateFailure.InvalidPackageMetadata(
                        "Package '${pkg.packageId}' targetSequence (${pkg.targetSequence}) exceeds " +
                            "manifest latestCatalogSequence ($latestSeq)."
                    )
                )
            }
            if (!seenPackageVersions.add(pkg.packageId to pkg.packageVersion)) {
                throw RemoteManifestException(
                    CatalogUpdateFailure.InvalidPackageMetadata(
                        "Duplicate package descriptor (${pkg.packageId}, v${pkg.packageVersion})."
                    )
                )
            }
            if (!seenBaseSequences.add(pkg.requiredBaseSequence)) {
                throw RemoteManifestException(
                    CatalogUpdateFailure.InvalidPackageMetadata(
                        "Duplicate package entry for requiredBaseSequence=${pkg.requiredBaseSequence}."
                    )
                )
            }
        }

        return RemoteCatalogManifest(
            format = format,
            manifestVersion = resolvedVersion,
            latestCatalogSequence = latestSeq,
            publishedAt = publishedAt,
            releaseTag = releaseTag,
            notes = notes,
            packages = resolvedPackages
        )
    }

    private fun readPackages(
        reader: JsonReader,
        allowLoopbackHttpForTesting: Boolean
    ): List<RemoteDeltaPackageDescriptor> {
        if (reader.peek() != JsonToken.BEGIN_ARRAY) {
            throw RemoteManifestException(
                CatalogUpdateFailure.InvalidPackageMetadata("Remote manifest 'packages' must be a JSON array.")
            )
        }
        val result = ArrayList<RemoteDeltaPackageDescriptor>()
        reader.beginArray()
        while (reader.hasNext()) {
            result.add(readPackageDescriptor(reader, allowLoopbackHttpForTesting))
        }
        reader.endArray()
        return result
    }

    private fun readPackageDescriptor(
        reader: JsonReader,
        allowLoopbackHttpForTesting: Boolean
    ): RemoteDeltaPackageDescriptor {
        if (reader.peek() != JsonToken.BEGIN_OBJECT) {
            throw RemoteManifestException(
                CatalogUpdateFailure.InvalidPackageMetadata("Each entry in 'packages' must be a JSON object.")
            )
        }
        var packageId: String? = null
        var packageVersion: Int? = null
        var deltaFormat: String? = null
        var deltaFormatVersion: Int? = null
        var requiredBaseSequence: Int? = null
        var targetSequence: Int? = null
        var minAppVersionCode: Int? = null
        var maxAppVersionCode: Int? = null
        var assetName: String? = null
        var downloadUrl: String? = null
        var sizeBytes: Long? = null
        var sha256: String? = null

        reader.beginObject()
        while (reader.hasNext()) {
            when (val key = reader.nextName()) {
                "packageId" -> packageId = readRequiredNonBlankString(reader, "package.packageId")
                "packageVersion" -> packageVersion = readRequiredInt(reader, "package.packageVersion")
                "deltaFormat" -> deltaFormat = readRequiredNonBlankString(reader, "package.deltaFormat")
                "deltaFormatVersion" -> deltaFormatVersion = readRequiredInt(reader, "package.deltaFormatVersion")
                "requiredBaseSequence" -> requiredBaseSequence = readRequiredInt(reader, "package.requiredBaseSequence")
                "targetSequence" -> targetSequence = readRequiredInt(reader, "package.targetSequence")
                "minAppVersionCode" -> minAppVersionCode = readRequiredInt(reader, "package.minAppVersionCode")
                "maxAppVersionCode" -> maxAppVersionCode = readNullableInt(reader, "package.maxAppVersionCode")
                "assetName" -> assetName = readRequiredNonBlankString(reader, "package.assetName")
                "downloadUrl" -> downloadUrl = readRequiredNonBlankString(reader, "package.downloadUrl")
                "sizeBytes" -> sizeBytes = readRequiredLong(reader, "package.sizeBytes")
                "sha256" -> sha256 = readRequiredNonBlankString(reader, "package.sha256")
                else -> throw RemoteManifestException(
                    CatalogUpdateFailure.InvalidPackageMetadata("Unknown package field '$key'.")
                )
            }
        }
        reader.endObject()

        val resolvedPackageId = packageId ?: throw RemoteManifestException(
            CatalogUpdateFailure.InvalidPackageMetadata("package.packageId is required.")
        )
        val resolvedPkgVersion = packageVersion ?: throw RemoteManifestException(
            CatalogUpdateFailure.InvalidPackageMetadata("package.packageVersion is required.")
        )
        if (resolvedPkgVersion < 1) {
            throw RemoteManifestException(
                CatalogUpdateFailure.InvalidPackageMetadata(
                    "package.packageVersion must be >= 1, got $resolvedPkgVersion."
                )
            )
        }
        val resolvedDeltaFormat = deltaFormat ?: throw RemoteManifestException(
            CatalogUpdateFailure.InvalidPackageMetadata("package.deltaFormat is required.")
        )
        if (resolvedDeltaFormat != CatalogDeltaManifest.FORMAT_ID) {
            throw RemoteManifestException(
                CatalogUpdateFailure.UnsupportedManifest(
                    "Unsupported package deltaFormat '$resolvedDeltaFormat'."
                )
            )
        }
        val resolvedDeltaFormatVersion = deltaFormatVersion ?: throw RemoteManifestException(
            CatalogUpdateFailure.InvalidPackageMetadata("package.deltaFormatVersion is required.")
        )
        if (resolvedDeltaFormatVersion != CatalogDeltaManifest.CURRENT_FORMAT_VERSION) {
            throw RemoteManifestException(
                CatalogUpdateFailure.UnsupportedManifest(
                    "Unsupported package deltaFormatVersion '$resolvedDeltaFormatVersion'."
                )
            )
        }

        val resolvedBaseSeq = requiredBaseSequence ?: throw RemoteManifestException(
            CatalogUpdateFailure.InvalidPackageMetadata("package.requiredBaseSequence is required.")
        )
        if (resolvedBaseSeq < 1) {
            throw RemoteManifestException(
                CatalogUpdateFailure.InvalidPackageMetadata(
                    "package.requiredBaseSequence must be >= 1, got $resolvedBaseSeq."
                )
            )
        }
        val resolvedTargetSeq = targetSequence ?: throw RemoteManifestException(
            CatalogUpdateFailure.InvalidPackageMetadata("package.targetSequence is required.")
        )
        if (resolvedTargetSeq <= resolvedBaseSeq) {
            throw RemoteManifestException(
                CatalogUpdateFailure.InvalidPackageMetadata(
                    "package.targetSequence ($resolvedTargetSeq) must be strictly greater than " +
                        "requiredBaseSequence ($resolvedBaseSeq)."
                )
            )
        }

        val resolvedMinApp = minAppVersionCode ?: throw RemoteManifestException(
            CatalogUpdateFailure.InvalidPackageMetadata("package.minAppVersionCode is required.")
        )
        if (resolvedMinApp < 1) {
            throw RemoteManifestException(
                CatalogUpdateFailure.InvalidPackageMetadata(
                    "package.minAppVersionCode must be >= 1, got $resolvedMinApp."
                )
            )
        }
        if (maxAppVersionCode != null && maxAppVersionCode < resolvedMinApp) {
            throw RemoteManifestException(
                CatalogUpdateFailure.InvalidPackageMetadata(
                    "package.maxAppVersionCode ($maxAppVersionCode) must be >= minAppVersionCode ($resolvedMinApp)."
                )
            )
        }

        val resolvedAssetName = assetName ?: throw RemoteManifestException(
            CatalogUpdateFailure.InvalidPackageMetadata("package.assetName is required.")
        )
        if (!CatalogUrlValidator.isSafeAssetName(resolvedAssetName)) {
            throw RemoteManifestException(
                CatalogUpdateFailure.InvalidPackageMetadata(
                    "package.assetName '$resolvedAssetName' is not a valid filename."
                )
            )
        }

        val rawUrl = downloadUrl ?: throw RemoteManifestException(
            CatalogUpdateFailure.InvalidPackageMetadata("package.downloadUrl is required.")
        )
        val urlValidation = CatalogUrlValidator.validateDownloadUrl(
            rawUrl = rawUrl,
            allowLoopbackHttpForTesting = allowLoopbackHttpForTesting
        )
        if (urlValidation.isFailure) {
            throw RemoteManifestException(
                CatalogUpdateFailure.InvalidPackageMetadata(
                    urlValidation.exceptionOrNull()?.message ?: "Invalid package.downloadUrl."
                )
            )
        }

        val resolvedSize = sizeBytes ?: throw RemoteManifestException(
            CatalogUpdateFailure.InvalidPackageMetadata("package.sizeBytes is required.")
        )
        if (resolvedSize <= 0L) {
            throw RemoteManifestException(
                CatalogUpdateFailure.InvalidPackageMetadata(
                    "package.sizeBytes must be > 0, got $resolvedSize."
                )
            )
        }

        val rawSha = sha256 ?: throw RemoteManifestException(
            CatalogUpdateFailure.InvalidPackageMetadata("package.sha256 is required.")
        )
        if (!SHA256_REGEX.matches(rawSha)) {
            throw RemoteManifestException(
                CatalogUpdateFailure.InvalidPackageMetadata(
                    "package.sha256 must be a valid 64-character hex SHA-256 digest."
                )
            )
        }

        return RemoteDeltaPackageDescriptor(
            packageId = resolvedPackageId,
            packageVersion = resolvedPkgVersion,
            deltaFormat = resolvedDeltaFormat,
            deltaFormatVersion = resolvedDeltaFormatVersion,
            requiredBaseSequence = resolvedBaseSeq,
            targetSequence = resolvedTargetSeq,
            minAppVersionCode = resolvedMinApp,
            maxAppVersionCode = maxAppVersionCode,
            assetName = resolvedAssetName,
            downloadUrl = urlValidation.getOrThrow().toString(),
            sizeBytes = resolvedSize,
            sha256 = rawSha.lowercase(Locale.ROOT)
        )
    }

    private fun readRequiredNonBlankString(reader: JsonReader, field: String): String {
        if (reader.peek() != JsonToken.STRING) {
            throw RemoteManifestException(
                CatalogUpdateFailure.InvalidPackageMetadata("Field '$field' must be a non-null string.")
            )
        }
        val value = reader.nextString().trim()
        if (value.isEmpty()) {
            throw RemoteManifestException(
                CatalogUpdateFailure.InvalidPackageMetadata("Field '$field' must not be blank.")
            )
        }
        return value
    }

    private fun readNullableNonBlankString(reader: JsonReader, field: String): String? {
        return when (reader.peek()) {
            JsonToken.NULL -> {
                reader.nextNull()
                null
            }
            JsonToken.STRING -> reader.nextString().trim().takeIf { it.isNotEmpty() }
            else -> throw RemoteManifestException(
                CatalogUpdateFailure.InvalidPackageMetadata("Field '$field' must be a string or null.")
            )
        }
    }

    private fun readNullableStringAllowEmpty(reader: JsonReader, field: String): String? {
        return when (reader.peek()) {
            JsonToken.NULL -> {
                reader.nextNull()
                null
            }
            JsonToken.STRING -> reader.nextString()
            else -> throw RemoteManifestException(
                CatalogUpdateFailure.InvalidPackageMetadata("Field '$field' must be a string or null.")
            )
        }
    }

    private fun readRequiredInt(reader: JsonReader, field: String): Int {
        if (reader.peek() != JsonToken.NUMBER) {
            throw RemoteManifestException(
                CatalogUpdateFailure.InvalidPackageMetadata("Field '$field' must be an integer.")
            )
        }
        val raw = reader.nextString()
        val parsed = raw.toDoubleOrNull()
            ?: throw RemoteManifestException(
                CatalogUpdateFailure.InvalidPackageMetadata("Field '$field' must be a valid integer.")
            )
        val asInt = parsed.toInt()
        if (parsed != asInt.toDouble()) {
            throw RemoteManifestException(
                CatalogUpdateFailure.InvalidPackageMetadata("Field '$field' must be an exact integer, got '$raw'.")
            )
        }
        return asInt
    }

    private fun readNullableInt(reader: JsonReader, field: String): Int? {
        return when (reader.peek()) {
            JsonToken.NULL -> {
                reader.nextNull()
                null
            }
            else -> readRequiredInt(reader, field)
        }
    }

    private fun readRequiredLong(reader: JsonReader, field: String): Long {
        if (reader.peek() != JsonToken.NUMBER) {
            throw RemoteManifestException(
                CatalogUpdateFailure.InvalidPackageMetadata("Field '$field' must be a long integer.")
            )
        }
        val raw = reader.nextString()
        return raw.toLongOrNull() ?: throw RemoteManifestException(
            CatalogUpdateFailure.InvalidPackageMetadata("Field '$field' must be an exact integer, got '$raw'.")
        )
    }
}

object RemoteCatalogManifestCodec {

    fun encode(manifest: RemoteCatalogManifest): String {
        val out = StringWriter()
        JsonWriter(out).use { writer ->
            writer.setIndent("  ")
            writer.beginObject()
            writer.name("format").value(manifest.format)
            writer.name("manifestVersion").value(manifest.manifestVersion.toLong())
            writer.name("latestCatalogSequence").value(manifest.latestCatalogSequence.toLong())
            if (manifest.publishedAt != null) {
                writer.name("publishedAt").value(manifest.publishedAt)
            }
            if (manifest.releaseTag != null) {
                writer.name("releaseTag").value(manifest.releaseTag)
            }
            if (manifest.notes.isNotEmpty()) {
                writer.name("notes").value(manifest.notes)
            }
            writer.name("packages").beginArray()
            for (pkg in manifest.packages) {
                writer.beginObject()
                writer.name("packageId").value(pkg.packageId)
                writer.name("packageVersion").value(pkg.packageVersion.toLong())
                writer.name("deltaFormat").value(pkg.deltaFormat)
                writer.name("deltaFormatVersion").value(pkg.deltaFormatVersion.toLong())
                writer.name("requiredBaseSequence").value(pkg.requiredBaseSequence.toLong())
                writer.name("targetSequence").value(pkg.targetSequence.toLong())
                writer.name("minAppVersionCode").value(pkg.minAppVersionCode.toLong())
                writer.name("maxAppVersionCode").value(pkg.maxAppVersionCode?.toLong())
                writer.name("assetName").value(pkg.assetName)
                writer.name("downloadUrl").value(pkg.downloadUrl)
                writer.name("sizeBytes").value(pkg.sizeBytes)
                writer.name("sha256").value(pkg.sha256)
                writer.endObject()
            }
            writer.endArray()
            writer.endObject()
        }
        return out.toString()
    }
}
