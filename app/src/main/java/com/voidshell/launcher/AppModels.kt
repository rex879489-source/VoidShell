package com.voidshell.launcher

enum class PermMode(val value: String) {
    ASK("ask"),
    ALLOW("allow"),
    DENY("deny");

    companion object {
        fun from(raw: String?): PermMode = entries.firstOrNull { it.value == raw } ?: ASK
    }
}

enum class AppSourceType(val value: String) {
    LOCAL_HTML("local_html"),
    GITHUB_HTML("github_html"),
    LIVE_URL("live_url");

    companion object {
        fun from(raw: String?): AppSourceType = entries.firstOrNull { it.value == raw } ?: LOCAL_HTML
    }
}

data class AppPermissions(
    var camera: PermMode = PermMode.ASK,
    var microphone: PermMode = PermMode.ASK,
    var location: PermMode = PermMode.ASK,
    var files: Boolean = true
)

data class WebMiniApp(
    val id: String,
    var name: String,
    var sourceType: AppSourceType,
    var sourceUrl: String = "",
    var customIcon: Boolean = false,
    val createdAt: Long = System.currentTimeMillis(),
    val permissions: AppPermissions = AppPermissions()
) {
    fun getOrigin(): String {
        return if (sourceType == AppSourceType.LIVE_URL) {
            try {
                val uri = android.net.Uri.parse(sourceUrl)
                "${uri.scheme}://${uri.authority}"
            } catch (_: Exception) {
                "https://$id.webapp.local"
            }
        } else {
            "https://$id.webapp.local"
        }
    }
}
