package moe.antimony.hoshi.shiori

/**
 * APK names the in-app preview channel accepts for one preview release and ABI.
 *
 * Shiori's preview workflow (.github/workflows/shiori-preview.yml) uploads
 * `Shiori-preview-<sha7>-<run>-<attempt>-<abi>.apk`; upstream Hoshi's name is still accepted so
 * upstream's preview tests and fixtures keep passing unchanged.
 */
internal fun previewApkNames(tagSuffix: String, abi: String): List<String> =
    PreviewApkPrefixes.map { prefix -> "$prefix-$tagSuffix-$abi.apk" }

internal val PreviewApkPrefixes = listOf("Shiori-preview", "Hoshi-Reader-preview")
