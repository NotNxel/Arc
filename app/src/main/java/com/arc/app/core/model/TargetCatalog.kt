package com.arc.app.core.model

/** User-facing description of one surface of a target app. */
data class SurfaceSpec(
    val surface: Surface,
    val label: String,
    val description: String,
)

/** A target app ARC knows how to shield. Pure data; detection lives in its rule engine. */
data class TargetApp(
    val packageName: String,
    val displayName: String,
    val surfaces: List<SurfaceSpec>,
) {
    fun spec(surface: Surface): SurfaceSpec? = surfaces.firstOrNull { it.surface == surface }
    fun key(surface: Surface) = PolicyKey(packageName, surface)
}

/**
 * The single list of targets shown on the dashboard and enforced by the service.
 * Adding YouTube Shorts = add a [TargetApp] here + register its engine in
 * `engine/TargetRegistry.kt`. Nothing in the service or overlay changes.
 */
object TargetCatalog {
    const val INSTAGRAM_PACKAGE = "com.instagram.android"

    val INSTAGRAM = TargetApp(
        packageName = INSTAGRAM_PACKAGE,
        displayName = "Instagram",
        surfaces = listOf(
            SurfaceSpec(Surface.SHORT_VIDEO, "REELS", "Reels tab, Reels viewer and Reels inside the Home feed"),
            SurfaceSpec(Surface.STORIES, "STORIES", "The full-screen Stories viewer"),
            SurfaceSpec(Surface.MESSAGES, "DMS", "Direct inbox and conversation threads"),
            SurfaceSpec(Surface.FULL_APP, "FULL APP", "Master lock for everything in Instagram"),
        ),
    )

    /** Not enabled yet; see engine/youtube/YouTubeShortsRuleEngine.kt. */
    val YOUTUBE = TargetApp(
        packageName = "com.google.android.youtube",
        displayName = "YouTube",
        surfaces = listOf(
            SurfaceSpec(Surface.SHORT_VIDEO, "SHORTS", "The Shorts player"),
            SurfaceSpec(Surface.FULL_APP, "FULL APP", "Master lock for everything in YouTube"),
        ),
    )

    val all: List<TargetApp> = listOf(INSTAGRAM)

    fun byPackage(packageName: String): TargetApp? = all.firstOrNull { it.packageName == packageName }

    fun defaultPolicy(key: PolicyKey): SurfacePolicy = when (key.surface) {
        Surface.SHORT_VIDEO -> SurfacePolicy(LimitMode.MIN_15, LimitMode.MIN_15)
        Surface.STORIES -> SurfacePolicy(LimitMode.OFF, LimitMode.MIN_15)
        Surface.MESSAGES -> SurfacePolicy(LimitMode.OFF, LimitMode.MIN_30)
        Surface.FULL_APP -> SurfacePolicy(LimitMode.OFF, LimitMode.MIN_30)
    }
}
