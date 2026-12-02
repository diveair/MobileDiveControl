package com.mobiledivecontrol.core

/** A model row is an upper bound. Every capture choice also needs a live lens/recorder result. */
class PhoneCameraResolutions private constructor(
    val modelName: String,
    val videoLabels: Set<String>,
    private val photoClasses: Set<String>?,
    private val jpegSizes: Map<String, Pair<Int, Int>>,
    val requiresPublic8K: Boolean,
) {
    fun allowsPhoto(label: String): Boolean = photoClasses == null || label in photoClasses
    fun jpegSize(megapixels: String, aspect: String): Pair<Int, Int>? = jpegSizes["$megapixels/$aspect"]

    companion object {
        private val qualities = mapOf(
            "640x480" to "SD 480p", "720x480" to "SD 480p", "1280x720" to "HD 720p",
            "1920x824" to "FHD 1920×824", "1920x1080" to "FHD", "2560x1440" to "QHD",
            "3840x2160" to "UHD 4K", "7680x4320" to "8K",
        )
        private val profiles by lazy {
            checkNotNull(PhoneCameraResolutions::class.java.getResourceAsStream("/phone-camera-resolutions.txt"))
                .bufferedReader().useLines { lines ->
                    buildMap {
                        for (line in lines) {
                            if (line.isBlank() || line.startsWith('#')) continue
                            val fields = line.split('|')
                            require(fields.size in 7..9)
                            val labels = fields[3].split(',').mapTo(mutableSetOf()) { qualities.getValue(it) }
                            val photos = fields[4].takeUnless { it == "*" }?.split(',')?.mapTo(mutableSetOf()) { "${it.toInt()}MP" }
                            val sizes = fields.getOrNull(7)?.split(',').orEmpty().associate { entry ->
                                val (setting, raster) = entry.split('=')
                                val (width, height) = raster.split('x').map(String::toInt)
                                require(width > 0 && height > 0)
                                setting to (width to height)
                            }
                            val recorderRule = fields.getOrNull(8)
                            require(recorderRule == null || recorderRule == "public-8k")
                            val profile = PhoneCameraResolutions(fields[1], labels, photos, sizes, recorderRule != null)
                            for (id in fields[2].split(',')) {
                                val key = fields[0].lowercase() to id.lowercase()
                                check(put(key, profile) == null) { "Duplicate phone identifier $key" }
                            }
                        }
                    }
                }
        }

        fun forDevice(manufacturer: String, model: String): PhoneCameraResolutions {
            val maker = manufacturer.trim().lowercase()
            val name = model.trim().lowercase()
            val exact = profiles[maker to name]
            if (exact != null) return exact
            // SM-S931W and SM-S931B/DS share the S25 entry. Plus, Ultra and FE have distinct numbers.
            if (maker == "samsung" && name.startsWith("sm-") && name.length >= 7) {
                profiles[maker to name.take(7)]?.let { return it }
            }
            return profiles.getValue("*" to "*")
        }
    }
}
