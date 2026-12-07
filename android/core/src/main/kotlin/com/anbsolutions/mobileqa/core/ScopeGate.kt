package com.anbsolutions.mobileqa.core

sealed class Decision {
    data object Allow : Decision()

    data class Deny(val reason: String) : Decision()

    val allowed: Boolean get() = this is Allow
}

/**
 * Decides every agent request before the phone looks at or touches anything.
 *
 * Rules:
 * - Deny by default: an app the owner has not granted is invisible and untouchable.
 * - Reads and actions are judged by the app actually in front, never by what the agent claims.
 * - Refusals about the app in front never name it, so an agent cannot learn what else is on the phone.
 * - Android's permission prompts are a narrow exception: an app allowed to tap may answer its own
 *   permission prompt (read, tap, back), but nothing may type into one.
 */
class ScopeGate(private val policy: Policy) {

    /**
     * @param foreground package of the app in front, or null if it cannot be determined.
     * @param target package named by the agent, for [Action.OPEN_APP].
     * @param lastAllowed the most recent allowed app in front; used when a permission prompt is showing.
     */
    fun decide(action: Action, foreground: String?, target: String? = null, lastAllowed: String? = null): Decision {
        return when (action) {
            Action.LIST_APPS -> Decision.Allow
            Action.OPEN_APP -> decideOpen(target)
            else -> decideInApp(action, foreground, lastAllowed)
        }
    }

    private fun decideOpen(target: String?): Decision {
        if (target == null || !Policy.isValidPackage(target)) return Decision.Deny("Invalid package name.")
        return if (policy.modeFor(target) == Mode.OFF) {
            Decision.Deny("The owner has not allowed that app. Call list_apps to see allowed apps.")
        } else {
            Decision.Allow
        }
    }

    private fun decideInApp(action: Action, foreground: String?, lastAllowed: String?): Decision {
        if (foreground == null) return Decision.Deny("Cannot tell which app is in front. Try again in a moment.")

        if (foreground in SYSTEM_DIALOG_PACKAGES) {
            val parentMode = policy.modeFor(lastAllowed)
            val ok = action in SYSTEM_DIALOG_ACTIONS && parentMode.allows(Action.TAP)
            return if (ok) {
                Decision.Allow
            } else {
                Decision.Deny(
                    "A system permission prompt is showing. Only read_screen, screenshot, tap and back are " +
                        "allowed on it, and only for an app in navigate or full mode.",
                )
            }
        }

        val mode = policy.modeFor(foreground)
        if (mode == Mode.OFF) {
            return Decision.Deny(
                "The app in front is not one you are allowed to use. Call open_app with an app from list_apps.",
            )
        }
        if (!mode.allows(action)) {
            return Decision.Deny(
                "This app is set to '${mode.key}'. ${action.tool} needs '${Mode.minimumFor(action).key}' " +
                    "or higher; only the phone's owner can change that.",
            )
        }
        return Decision.Allow
    }

    /** True if being in [foreground] after an action is fine; false means the agent left its allowed apps. */
    fun inScope(foreground: String?): Boolean =
        foreground != null && (policy.modeFor(foreground) != Mode.OFF || foreground in SYSTEM_DIALOG_PACKAGES)

    companion object {
        /** Packages that show Android's runtime permission prompts. */
        val SYSTEM_DIALOG_PACKAGES = setOf(
            "com.android.permissioncontroller",
            "com.google.android.permissioncontroller",
        )

        private val SYSTEM_DIALOG_ACTIONS = setOf(Action.READ_SCREEN, Action.SCREENSHOT, Action.TAP, Action.BACK)
    }
}
