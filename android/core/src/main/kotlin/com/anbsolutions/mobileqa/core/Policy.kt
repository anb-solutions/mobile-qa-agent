package com.anbsolutions.mobileqa.core

/** Something an agent asks the phone to do. */
enum class Action(val tool: String) {
    LIST_APPS("list_apps"),
    OPEN_APP("open_app"),
    READ_SCREEN("read_screen"),
    SCREENSHOT("screenshot"),
    SCROLL("scroll"),
    BACK("back"),
    TAP("tap"),
    TYPE_TEXT("type_text");

    companion object {
        fun fromTool(tool: String): Action? = entries.firstOrNull { it.tool == tool }
    }
}

/**
 * How much an agent may do in one app. Each mode includes everything the one before allows.
 * Every app starts as [OFF].
 */
enum class Mode(val key: String, val label: String) {
    OFF("off", "Off"),
    VIEW_ONLY("view_only", "View only"),
    NAVIGATE("navigate", "Navigate"),
    FULL("full", "Full");

    fun allows(action: Action): Boolean = when (action) {
        Action.LIST_APPS -> true
        Action.OPEN_APP, Action.READ_SCREEN, Action.SCREENSHOT, Action.SCROLL, Action.BACK -> this != OFF
        Action.TAP -> this == NAVIGATE || this == FULL
        Action.TYPE_TEXT -> this == FULL
    }

    companion object {
        fun fromKey(key: String): Mode? = entries.firstOrNull { it.key == key }

        /** The least mode that allows [action]. */
        fun minimumFor(action: Action): Mode = entries.first { it.allows(action) }
    }
}

/** The owner's grants: package name -> mode. Anything not listed is [Mode.OFF]. */
data class Policy(val apps: Map<String, Mode> = emptyMap()) {
    fun modeFor(pkg: String?): Mode = if (pkg == null) Mode.OFF else apps[pkg] ?: Mode.OFF

    /** Packages with any access, in a stable order. */
    val allowedPackages: List<String>
        get() = apps.filterValues { it != Mode.OFF }.keys.sorted()

    fun with(pkg: String, mode: Mode): Policy =
        if (mode == Mode.OFF) Policy(apps - pkg) else Policy(apps + (pkg to mode))

    /** One `package=mode` per line. Only granted apps are stored. */
    fun encode(): String = allowedPackages.joinToString("\n") { "$it=${apps.getValue(it).key}" }

    companion object {
        private val PACKAGE = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+$")

        fun isValidPackage(pkg: String): Boolean = pkg.length <= 200 && PACKAGE.matches(pkg)

        /** Lines that are malformed or name an unknown mode are dropped, which leaves that app OFF. */
        fun decode(text: String?): Policy {
            if (text.isNullOrBlank()) return Policy()
            val apps = mutableMapOf<String, Mode>()
            for (line in text.lineSequence()) {
                val eq = line.indexOf('=')
                if (eq <= 0) continue
                val pkg = line.substring(0, eq).trim()
                val mode = Mode.fromKey(line.substring(eq + 1).trim()) ?: continue
                if (isValidPackage(pkg) && mode != Mode.OFF) apps[pkg] = mode
            }
            return Policy(apps)
        }
    }
}
