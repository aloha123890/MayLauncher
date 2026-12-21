package vn.maylauncher.car.license

enum class LicenseTier {
    FREE,
    PRO,
    PERSONAL_OWNER
}

enum class FeatureFlag(val key: String) {
    PIP_EMBED("pip_embed"),
    PIP_CUSTOM_DPI("pip_custom_dpi"),
    CUSTOM_DOCK("custom_dock"),
    OTA_SILENT("ota_silent"),
    CLOUD_SYNC("cloud_sync"),
    VOICE_AI("voice_ai")
}

data class LicenseState(
    val tier: LicenseTier,
    val deviceId: String,
    val unlockedFeatures: Set<FeatureFlag>,
    val expiresAtEpochSec: Long?,
    val note: String
) {
    fun hasFeature(flag: FeatureFlag): Boolean = unlockedFeatures.contains(flag)
}
