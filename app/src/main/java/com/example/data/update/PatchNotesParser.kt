package com.example.data.update

object PatchNotesParser {

    private val METADATA_COMMENT_REGEX = Regex(
        """<!--\s*animend-release:\s*(.*?)\s*-->""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )
    private val VERSION_CODE_KV_REGEX = Regex("""versionCode\s*=\s*(\d+)""", RegexOption.IGNORE_CASE)
    private val VERSION_NAME_KV_REGEX = Regex("""versionName\s*=\s*([^\s>]+)""", RegexOption.IGNORE_CASE)
    private val SHA256_KV_REGEX = Regex("""sha256\s*=\s*([0-9a-fA-F]{64})""", RegexOption.IGNORE_CASE)
    private val FALLBACK_VERSION_CODE_REGEX = Regex(
        """Version\s+Code[^0-9\n]*(\d+)""",
        RegexOption.IGNORE_CASE
    )
    private val CHANGELOG_HEADER_REGEX = Regex("""^##\s+\[([^\]]+)\][^\n]*$""")

    data class ReleaseMetadataFooter(
        val versionCode: Int?,
        val versionName: String?,
        val sha256: String?
    )

    fun extractMetadataFooter(markdown: String?): ReleaseMetadataFooter {
        if (markdown.isNullOrBlank()) {
            return ReleaseMetadataFooter(null, null, null)
        }
        val footerMatch = METADATA_COMMENT_REGEX.find(markdown)
        val attrs = footerMatch?.groupValues?.getOrNull(1).orEmpty()
        val versionCode = VERSION_CODE_KV_REGEX.find(attrs)?.groupValues?.getOrNull(1)?.toIntOrNull()
            ?: FALLBACK_VERSION_CODE_REGEX.find(markdown)?.groupValues?.getOrNull(1)?.toIntOrNull()
        val versionName = VERSION_NAME_KV_REGEX.find(attrs)?.groupValues?.getOrNull(1)?.trim()
        val sha256 = SHA256_KV_REGEX.find(attrs)?.groupValues?.getOrNull(1)?.lowercase()
        return ReleaseMetadataFooter(
            versionCode = versionCode,
            versionName = versionName,
            sha256 = sha256
        )
    }

    fun parseReleaseBody(
        markdown: String?,
        versionName: String,
        versionCode: Int,
        publishedAt: String? = null
    ): AppReleaseNotes {
        val raw = markdown.orEmpty().trim()
        val cleaned = METADATA_COMMENT_REGEX.replace(raw, "").trim()
        val lines = cleaned.lines()

        val added = ArrayList<String>()
        val changed = ArrayList<String>()
        val fixed = ArrayList<String>()
        val summaryLines = ArrayList<String>()

        var currentSection: String? = null
        var inVerificationSection = false

        for (rawLine in lines) {
            val trimmed = rawLine.trim()
            if (trimmed.startsWith("# ") && currentSection == null) {
                continue
            }
            if (trimmed.startsWith("### ") || trimmed.startsWith("## ")) {
                val heading = trimmed.trimStart('#').trim().lowercase()
                inVerificationSection = heading.startsWith("verification") || heading.startsWith("checksum")
                currentSection = when {
                    heading.startsWith("added") -> "added"
                    heading.startsWith("changed") || heading.startsWith("improved") -> "changed"
                    heading.startsWith("fixed") || heading.startsWith("bug") -> "fixed"
                    else -> null
                }
                continue
            }
            if (inVerificationSection || trimmed.isEmpty()) continue

            val bullet = stripBulletPrefix(trimmed)
            if (bullet != null && currentSection != null) {
                when (currentSection) {
                    "added" -> added.add(bullet)
                    "changed" -> changed.add(bullet)
                    "fixed" -> fixed.add(bullet)
                }
            } else if (currentSection == null) {
                summaryLines.add(bullet ?: trimmed)
            }
        }

        return AppReleaseNotes(
            versionName = versionName,
            versionCode = versionCode,
            publishedAt = publishedAt,
            added = added,
            changed = changed,
            fixed = fixed,
            summaryBody = summaryLines.joinToString("\n").trim(),
            rawMarkdown = raw
        )
    }

    fun parseChangelogSection(
        changelogMarkdown: String,
        targetVersionName: String,
        targetVersionCode: Int
    ): AppReleaseNotes? {
        val normalizedTarget = targetVersionName.trim().removePrefix("v")
        val lines = changelogMarkdown.lines()
        val sectionLines = ArrayList<String>()
        var capturing = false

        for (line in lines) {
            val headerMatch = CHANGELOG_HEADER_REGEX.matchEntire(line.trim())
            if (headerMatch != null) {
                if (capturing) break
                val sectionVersion = headerMatch.groupValues[1].trim().removePrefix("v")
                if (sectionVersion == normalizedTarget) {
                    capturing = true
                }
                continue
            }
            if (capturing) {
                sectionLines.add(line)
            }
        }

        if (!capturing || sectionLines.isEmpty()) return null
        return parseReleaseBody(
            markdown = sectionLines.joinToString("\n"),
            versionName = normalizedTarget,
            versionCode = targetVersionCode
        )
    }

    private fun stripBulletPrefix(trimmed: String): String? {
        return when {
            trimmed.startsWith("- ") -> trimmed.removePrefix("- ").trim()
            trimmed.startsWith("* ") -> trimmed.removePrefix("* ").trim()
            trimmed.startsWith("• ") -> trimmed.removePrefix("• ").trim()
            else -> null
        }?.takeIf { it.isNotEmpty() }
    }
}
