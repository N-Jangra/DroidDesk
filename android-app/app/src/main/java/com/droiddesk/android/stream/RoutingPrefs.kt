package com.droiddesk.android.stream

enum class ScreenRoute(val value: String) {
    DUPLICATE("duplicate"),
    PC_ONLY("pc-only");

    companion object {
        fun from(value: String?): ScreenRoute = when (value?.lowercase()) {
            "pc-only" -> PC_ONLY
            else -> DUPLICATE
        }
    }
}

enum class AudioRoute(val value: String) {
    MOBILE_ONLY("mobile"),
    PC_ONLY("pc"),
    BOTH("both");

    companion object {
        fun from(value: String?): AudioRoute = when (value?.lowercase()) {
            "mobile" -> MOBILE_ONLY
            "pc" -> PC_ONLY
            else -> BOTH
        }
    }
}

data class RoutingPrefs(
    val screenRoute: ScreenRoute = ScreenRoute.DUPLICATE,
    val audioRoute: AudioRoute = AudioRoute.BOTH,
)
