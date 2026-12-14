package com.smushytaco.apkshelf

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledOnOs
import org.junit.jupiter.api.condition.OS

@EnabledOnOs(OS.WINDOWS)
class WindowsFoldersTest {
    @Test fun exportStartsInTheWindowsDownloadsFolder() {
        val downloads = WindowsFolders.downloads()
        assumeTrue(downloads != null, "Windows Downloads folder unavailable")
        assertTrue(downloads!!.isAbsolute)
        if (downloads.isDirectory) assertEquals(downloads, exportDirectory())
    }
}
