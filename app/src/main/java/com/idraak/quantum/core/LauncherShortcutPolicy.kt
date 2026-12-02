package com.idraak.quantum.core

/** Pure rules for user-pinned launcher shortcuts. */
internal object LauncherShortcutPolicy {
    const val MAX_PINNED_SHORTCUTS = 12
    const val PREFERENCE_KEY = "launcher_pinned_packages"

    fun add(
        existing: Set<String>,
        packageName: String,
        ownPackageName: String
    ): Set<String>? {
        val candidate = packageName.trim()
        if (candidate.isEmpty() || candidate == ownPackageName || candidate in existing) return null
        if (existing.size >= MAX_PINNED_SHORTCUTS) return null
        return (existing + candidate).toSortedSet()
    }

    fun preferenceKey(packageName: String): String =
        "launcher_app_" + packageName.trim().replace('.', '_').replace('-', '_')
}
