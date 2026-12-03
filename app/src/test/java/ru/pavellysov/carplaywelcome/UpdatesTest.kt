package ru.pavellysov.carplaywelcome

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class UpdatesTest {
    @Test
    fun apkMustMatchPackageAndMetadataAndBeNewer() {
        assertTrue(Updates.validApkVersion("app", "app", 2, 2, 1))
        assertFalse(Updates.validApkVersion("other", "app", 2, 2, 1))
        assertFalse(Updates.validApkVersion("app", "app", 3, 2, 1))
        assertFalse(Updates.validApkVersion("app", "app", 2, 2, 2))
    }
}
