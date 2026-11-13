package com.sihiver.mqltv.model

data class Channel(
    val id: Int,
    val name: String,
    val url: String,
    val logo: String = "",
    val category: String = "General",
    val source: String = "", // playlist URL / manual / paste
    val drmLicenseUrl: String = "" // Widevine license URL (optional)
) {
    fun getTitle(): String = name
    fun getGroupTitle(): String = category
    fun getLogoUrl(): String = logo
    fun isLive(): Boolean = true
    fun getViewerCount(): Int = 0
    fun getSourceId(): String = id.toString()
}
