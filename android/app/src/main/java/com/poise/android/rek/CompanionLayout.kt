package com.poise.android.rek

internal enum class CompanionLayoutMode(val showProgram: Boolean,val showCamera: Boolean) {
    SPLIT(true,true), PROGRAM(true,false), CAMERA(false,true), CONTROLS(false,false)
}

/** UI-only preferences. Never persist capture consent, peer identity or invites. */
internal data class CompanionLayoutConfig(
    val mode: CompanionLayoutMode = CompanionLayoutMode.SPLIT,
    val heightDp: Int = 190,
    val cameraFirst: Boolean = false,
    val wideSplit: Boolean = true
) {
    fun sanitized() = copy(heightDp = heightDp.coerceIn(120,320))
    companion object {
        fun fromStored(mode: String?,height: Int,cameraFirst: Boolean,wideSplit: Boolean) =
            CompanionLayoutConfig(CompanionLayoutMode.values().firstOrNull { it.name == mode }
                ?: CompanionLayoutMode.SPLIT,height,cameraFirst,wideSplit).sanitized()
    }
}
