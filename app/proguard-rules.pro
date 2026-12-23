# AniMend R8 / ProGuard keep rules (release build type only).
# Debug builds stay unminified.

# Preserve generic signatures, annotations, inner/enclosing class metadata, and stack-trace
# line numbers needed by Room, Moshi adapters, Kotlin reflection, enums, and crash diagnostics.
-keepattributes Signature,*Annotation*,InnerClasses,EnclosingMethod,SourceFile,LineNumberTable

# Preserve Kotlin @Metadata so Moshi's KotlinJsonAdapterFactory (used by BackupCodec) can inspect
# property names, nullability, and default parameter values at runtime.
-keep class kotlin.Metadata { *; }

# Keep existing remote connectivity helper package.
-keep class com.example.data.remote.** { *; }
-keepclassmembers class com.example.data.remote.** { *; }

# Room: keep database implementation classes (looked up by name via Class.forName),
# entities, DAOs, and DAO query projection types.
-keep class com.example.data.local.AniMendDatabase { *; }
-keep class com.example.data.local.AniMendDatabase_Impl { *; }
-keep class * extends androidx.room.RoomDatabase { *; }
-keep @androidx.room.Entity class * { *; }
-keep @androidx.room.Dao class * { *; }
-keep class com.example.data.local.entity.** { *; }
-keep class com.example.data.local.dao.** { *; }

# WorkManager: worker class names are persisted and instantiated reflectively.
-keep class * extends androidx.work.ListenableWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}
-keep class com.example.data.catalog.remote.CatalogUpdateWorker { *; }
-keep class com.example.data.catalog.remote.CatalogUpdateWorker$Factory { *; }

# Moshi: keep @JsonClass backup models, generated *JsonAdapter constructors, and Json annotations.
-keep @com.squareup.moshi.JsonClass class * { *; }
-keep class *JsonAdapter {
    public <init>(com.squareup.moshi.Moshi);
    public <init>(com.squareup.moshi.Moshi, java.lang.reflect.Type[]);
}
-keepclassmembers class * {
    @com.squareup.moshi.Json *;
    @com.squareup.moshi.FromJson *;
    @com.squareup.moshi.ToJson *;
}
-keep class com.example.data.backup.** { *; }

# Catalogue delta, manifest, receipts, and GitHub update-check JSON models
# (parsed with streaming android.util.JsonReader / JsonWriter; kept for safe deserialization/diagnostics).
-keep class com.example.data.catalog.CatalogDeltaManifest { *; }
-keep class com.example.data.catalog.CatalogDeltaCounts { *; }
-keep class com.example.data.catalog.AnimeInsertRecord { *; }
-keep class com.example.data.catalog.AnimePatchRecord { *; }
-keep class com.example.data.catalog.AnimeDeactivationRecord { *; }
-keep class com.example.data.catalog.AnimeRelationUpsertRecord { *; }
-keep class com.example.data.catalog.CatalogDeltaOperations { *; }
-keep class com.example.data.catalog.FieldPatch { *; }
-keep class com.example.data.catalog.FieldPatch$* { *; }
-keep class com.example.data.catalog.remote.RemoteCatalogManifest { *; }
-keep class com.example.data.catalog.remote.RemoteDeltaPackageDescriptor { *; }
-keep class com.example.data.catalog.remote.GitHubRelease { *; }
-keep class com.example.data.catalog.remote.GitHubReleaseAsset { *; }
-keep class com.example.data.catalog.remote.DiscoveredReleaseManifest { *; }
-keep class com.example.data.update.RemoteAppRelease { *; }
-keep class com.example.data.update.AppReleaseNotes { *; }
-keep class com.example.data.update.GitHubAppReleaseEntry { *; }

# Enums serialized or resolved by name (storage/backup/delta/UI state).
-keepclassmembers enum * {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}
-keep enum com.example.domain.model.WatchStatus { *; }
-keep enum com.example.data.local.entity.AnimeRelationType { *; }
-keep enum com.example.data.catalog.DeltaRejectionReason { *; }
-keep enum com.example.data.backup.RestoreMode { *; }
-keep enum com.example.domain.model.SortOption { *; }
-keep enum com.example.ui.viewmodel.WatchlistFilterTab { *; }
-keep enum com.example.ui.viewmodel.CatalogRefreshStatusKind { *; }

# OkHttp references optional JVM TLS provider classes that are not bundled on Android.
-dontwarn org.bouncycastle.jsse.**
-dontwarn org.conscrypt.**
-dontwarn org.openjsse.**


