package com.mobiledivecontrol.ui.camera

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** MP-02: a model's photo size-class table must never leave a lens with native stills unable to shoot. */
class PhotoSizeClassFallbackTest {
    private val galaxyClasses = setOf("10MP", "12MP", "13MP", "50MP")

    @Test
    fun classesInsideTheModelTableAreOfferedUnchanged() {
        val classes = mapOf("12MP" to (4000 to 3000), "50MP" to (8160 to 6120), "200MP" to (16320 to 12240))
        assertEquals(
            mapOf("12MP" to (4000 to 3000), "50MP" to (8160 to 6120)),
            photoClassesWithinProfile(classes, "200MP" to (16320 to 12240)) { it in galaxyClasses },
        )
        assertEquals(classes, photoClassesWithinProfile(classes, "200MP" to (16320 to 12240)) { true })
    }

    @Test
    fun aLensWhoseEveryClassFallsOutsideTheTableKeepsItsLargestNativeSize() {
        val nineMegapixels = 3392 to 2544
        assertEquals(
            mapOf("9MP" to nineMegapixels),
            photoClassesWithinProfile(mapOf("9MP" to nineMegapixels), "9MP" to nineMegapixels) { it in galaxyClasses },
        )
    }
}
