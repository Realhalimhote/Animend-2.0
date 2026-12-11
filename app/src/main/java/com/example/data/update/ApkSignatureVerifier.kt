package com.example.data.update

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.os.Build
import androidx.core.content.pm.PackageInfoCompat
import java.io.File
import java.security.MessageDigest

sealed interface ApkVerificationResult {
    data class Valid(
        val packageName: String,
        val versionCode: Long,
        val versionName: String?,
        val signingCertSha256Digests: Set<String>
    ) : ApkVerificationResult

    data class Invalid(val failure: AppUpdateFailure.VerificationFailed) : ApkVerificationResult
}

interface InstalledSigningCertProvider {
    fun getInstalledSigningCertSha256(): Set<String>
}

interface ArchivePackageInspector {
    fun inspectArchive(apkFile: File): ArchivePackageMetadata?
}

data class ArchivePackageMetadata(
    val packageName: String,
    val versionCode: Long,
    val versionName: String?,
    val signingCertSha256Digests: Set<String>
)

/**
 * Verifies a downloaded APK's package ID, numeric versionCode progression, and signing
 * certificate compatibility against the currently installed AniMend build before launch.
 */
class ApkSignatureVerifier(
    private val expectedPackageName: String = "com.drxgon.animend",
    private val archiveInspector: ArchivePackageInspector,
    private val installedCertProvider: InstalledSigningCertProvider
) {

    constructor(
        context: Context,
        expectedPackageName: String = "com.drxgon.animend"
    ) : this(
        expectedPackageName = expectedPackageName,
        archiveInspector = AndroidArchivePackageInspector(context.applicationContext),
        installedCertProvider = AndroidInstalledSigningCertProvider(context.applicationContext)
    )

    fun verify(
        apkFile: File,
        expectedMinVersionCode: Int,
        currentInstalledVersionCode: Int
    ): ApkVerificationResult {
        if (!apkFile.isFile || apkFile.length() <= 0L) {
            return ApkVerificationResult.Invalid(
                AppUpdateFailure.VerificationFailed("Downloaded APK file is missing or empty.")
            )
        }

        val metadata = archiveInspector.inspectArchive(apkFile)
            ?: return ApkVerificationResult.Invalid(
                AppUpdateFailure.VerificationFailed(
                    "Unable to parse downloaded APK archive metadata."
                )
            )

        if (metadata.packageName != expectedPackageName) {
            return ApkVerificationResult.Invalid(
                AppUpdateFailure.VerificationFailed(
                    "APK package ID '${metadata.packageName}' does not match '$expectedPackageName'."
                )
            )
        }

        if (metadata.versionCode <= currentInstalledVersionCode.toLong() ||
            metadata.versionCode < expectedMinVersionCode.toLong()
        ) {
            return ApkVerificationResult.Invalid(
                AppUpdateFailure.VerificationFailed(
                    "APK versionCode (${metadata.versionCode}) is not newer than installed build ($currentInstalledVersionCode)."
                )
            )
        }

        if (metadata.signingCertSha256Digests.isEmpty()) {
            return ApkVerificationResult.Invalid(
                AppUpdateFailure.VerificationFailed("Downloaded APK does not contain a readable signing certificate.")
            )
        }

        val installedCerts = installedCertProvider.getInstalledSigningCertSha256()
        if (installedCerts.isNotEmpty()) {
            val sharesSigner = metadata.signingCertSha256Digests.any { it in installedCerts }
            if (!sharesSigner) {
                return ApkVerificationResult.Invalid(
                    AppUpdateFailure.VerificationFailed(
                        "Update APK signing certificate does not match the installed AniMend app signature."
                    )
                )
            }
        }

        return ApkVerificationResult.Valid(
            packageName = metadata.packageName,
            versionCode = metadata.versionCode,
            versionName = metadata.versionName,
            signingCertSha256Digests = metadata.signingCertSha256Digests
        )
    }

    internal class AndroidArchivePackageInspector(
        private val context: Context
    ) : ArchivePackageInspector {
        @Suppress("DEPRECATION")
        override fun inspectArchive(apkFile: File): ArchivePackageMetadata? {
            val pm = context.packageManager
            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                PackageManager.GET_SIGNING_CERTIFICATES
            } else {
                PackageManager.GET_SIGNATURES
            }
            val info = pm.getPackageArchiveInfo(apkFile.absolutePath, flags) ?: return null
            val certs = extractSigningCertSha256(info)
            return ArchivePackageMetadata(
                packageName = info.packageName.orEmpty(),
                versionCode = PackageInfoCompat.getLongVersionCode(info),
                versionName = info.versionName,
                signingCertSha256Digests = certs
            )
        }
    }

    internal class AndroidInstalledSigningCertProvider(
        private val context: Context
    ) : InstalledSigningCertProvider {
        @Suppress("DEPRECATION")
        override fun getInstalledSigningCertSha256(): Set<String> {
            val pm = context.packageManager
            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                PackageManager.GET_SIGNING_CERTIFICATES
            } else {
                PackageManager.GET_SIGNATURES
            }
            val info = runCatching { pm.getPackageInfo(context.packageName, flags) }.getOrNull()
                ?: return emptySet()
            return extractSigningCertSha256(info)
        }
    }

    companion object {
        @Suppress("DEPRECATION")
        fun extractSigningCertSha256(packageInfo: PackageInfo): Set<String> {
            val signatures: Array<Signature>? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val signingInfo = packageInfo.signingInfo
                when {
                    signingInfo == null -> null
                    signingInfo.hasMultipleSigners() -> signingInfo.apkContentsSigners
                    else -> signingInfo.signingCertificateHistory
                }
            } else {
                packageInfo.signatures
            }
            if (signatures.isNullOrEmpty()) return emptySet()
            return signatures.map { sig -> sha256Hex(sig.toByteArray()) }.toSet()
        }

        fun sha256Hex(bytes: ByteArray): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            return digest.joinToString("") { "%02x".format(it) }
        }
    }
}
