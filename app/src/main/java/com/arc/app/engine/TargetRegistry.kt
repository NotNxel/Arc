package com.arc.app.engine

import com.arc.app.engine.instagram.InstagramRuleEngine
import com.arc.app.engine.youtube.YouTubeRuleEngine

/** Engines the service enforces. Keep in sync with `TargetCatalog.all`. */
object TargetRegistry {

    val engines: List<TargetAppRuleEngine> = listOf(
        InstagramRuleEngine(),
        YouTubeRuleEngine(),
    )

    private val byPackage: Map<String, TargetAppRuleEngine> = engines.associateBy { it.target.packageName }

    fun forPackage(packageName: String?): TargetAppRuleEngine? = packageName?.let(byPackage::get)

    fun isTarget(packageName: CharSequence?): Boolean = packageName != null && packageName.toString() in byPackage
}
