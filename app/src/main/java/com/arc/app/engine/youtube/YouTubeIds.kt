package com.arc.app.engine.youtube

/**
 * YouTube (`com.google.android.youtube`) resource-id names. YouTube's UI is mostly Litho
 * components without ids, so only a few stable structural ids are used; everything else is
 * geometry. Baseline: ids used by AwayDoomscrollin and Scrolless (late 2026).
 *
 * YouTube, like Instagram, calls short-form video "reel" internally.
 */
internal object YouTubeIds {
    /** Any of these on screen = the full-screen Shorts player. */
    val SHORTS = listOf(
        "reel_recycler",
        "reel_player_page_container",
        "shorts_player",
        "shorts_video",
        "reel_watch_sequence",
        "reel_watch_fragment_root",
    )

    /** Bottom navigation; newer builds use bottom_bar_container, older pivot_bar. */
    val BOTTOM_BAR = listOf("bottom_bar_container", "pivot_bar")

    /** The logo in Home's / Subscriptions' top toolbar: proves a browse feed is the live screen. */
    const val HOME_LOGO = "youtube_logo"

    /** The scrolling list of Home / Subscriptions (and some other lists). */
    const val FEED_LIST = "results"

    /** Search screens (field and results). Search stays allowed in Study-only mode. */
    val SEARCH = listOf("search_query", "search_box", "search_edit_text", "search_layout")

    /** A real watch page shows both; the minimized player and Home's inline previews do not. */
    const val WATCH_PLAYER = "watch_player"
    const val WATCH_PANEL = "watch_panel"

    /** Cheap fingerprint for [YouTubeRuleEngine.probe]. */
    val PROBE = listOf("reel_recycler", HOME_LOGO, WATCH_PLAYER, "search_query")
}
