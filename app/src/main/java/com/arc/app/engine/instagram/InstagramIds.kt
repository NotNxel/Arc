package com.arc.app.engine.instagram

/**
 * Instagram resource-id *names* (never hex values, never class names). Instagram keeps these
 * un-obfuscated, but renames some every few months.
 *
 * Naming quirk worth knowing: internally Instagram calls Stories "reel" and Reels "clips".
 * So `reel_viewer_*` is the Stories viewer and `clips_*` is Reels.
 *
 * Baseline: ids observed in Instagram 45x (late 2026) by open-source blockers (Scrolless,
 * AwayDoomscrollin, ReelGuard). When something stops matching, re-harvest with:
 *
 *   adb shell uiautomator dump /sdcard/ui.xml && adb pull /sdcard/ui.xml
 *   grep -o 'resource-id="com.instagram.android:id/[^"]*"' ui.xml | sort -u
 *
 * (Pause any playing video first; uiautomator times out waiting for idle while video plays.)
 * ARC's debug builds also log the matched ids per scan under the "ARC/Scan" logcat tag.
 */
internal object InstagramIds {

    // ---- Bottom navigation -------------------------------------------------------------------
    const val TAB_BAR = "tab_bar"
    const val TAB_HOME = "feed_tab"
    const val TAB_SEARCH = "search_tab"
    const val TAB_REELS = "clips_tab"
    const val TAB_DIRECT = "direct_tab"
    const val TAB_PROFILE = "profile_tab"
    const val TAB_CREATE = "creation_tab"
    val TABS = listOf(TAB_HOME, TAB_SEARCH, TAB_REELS, TAB_DIRECT, TAB_PROFILE, TAB_CREATE)

    /** English content descriptions, used only if the tab ids above stop matching. */
    val REELS_TAB_LABELS = listOf("Reels")
    val DIRECT_TAB_LABELS = listOf("Messages", "Direct", "Messenger", "Chats")

    // ---- Reels viewer (Reels tab, Reels opened from feed/Explore/profile) --------------------
    const val CLIPS_PAGER = "clips_viewer_view_pager"
    const val CLIPS_CONTAINER = "clips_video_container"
    const val CLIPS_ROOT = "root_clips_layout"
    const val CLIPS_MEDIA = "clips_media_component"
    const val CLIPS_SINGLE_MEDIA = "clips_single_media_component"
    val CLIPS_SHELL = listOf(CLIPS_PAGER, CLIPS_CONTAINER, CLIPS_ROOT)

    /**
     * A Reel opened from a DM renders the same clips shell plus a reply bar. It is still a Reel
     * (blocked with Reels) unless the user turns on "Allow Reels sent in chats", and never
     * when Instagram shows its algorithmic "suggested" carousel.
     */
    val DM_REEL_PLAYER_MARKERS = listOf("reply_bar_container", "reel_viewer_message_composer")
    const val SUGGESTED_TITLE = "suggested_title"

    // ---- Stories viewer ----------------------------------------------------------------------
    val STORY_VIEWER_ROOTS = listOf("reel_viewer_root", "story_viewer_container")
    const val STORY_PROGRESS = "reel_viewer_progress_bar"
    val STORY_PROGRESS_COMPANIONS = listOf("reel_viewer_media_container", "reel_viewer_header_container")
    const val STORY_TOOLBAR = "reel_item_toolbar_container"
    const val STORY_MEDIA = "reel_viewer_media_container"

    // ---- Direct messages ---------------------------------------------------------------------
    val DM_INBOX = listOf(
        "direct_inbox_action_bar",
        "direct_inbox_search_bar",
        "inbox_refreshable_thread_list_recyclerview",
    )
    val DM_THREAD = listOf(
        "direct_thread_header",
        "row_thread_composer_edittext",
        "row_thread_composer_container",
        "message_composer_bar",
        "direct_thread_list",
        "direct_thread_content_below_action_bar",
    )
    /** Composer hint prefixes ("Message…"), checked only on the focused input as a fallback. */
    val DM_COMPOSER_HINTS = listOf("Message")

    // ---- Home feed ---------------------------------------------------------------------------
    const val FEED_ACTION_BAR = "main_feed_action_bar"
    const val FEED_POST_HEADER = "row_feed_profile_header"

    /** Media holders of Reels inside the feed. Every feed video is a Reel nowadays. */
    val FEED_REEL_MEDIA = listOf("video_container", "video_states")

    /**
     * The cheap "did the screen change kind?" fingerprint checked on content changes: Stories
     * viewer, Reels viewer, DM thread, DM inbox. Four lookups instead of ~25.
     */
    val PROBE = listOf("reel_viewer_root", CLIPS_PAGER, "direct_thread_header", "direct_inbox_action_bar")
}
