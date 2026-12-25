package com.f300.aiptt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class StorageManagerTest {
    @Test
    fun formatsBytesForStorageRows() {
        assertEquals("0 B", formatStorageBytes(0))
        assertEquals("512 B", formatStorageBytes(512))
        assertEquals("1.0 KB", formatStorageBytes(1024))
        assertEquals("1.50 MB", formatStorageBytes(1_572_864))
        assertEquals("2.00 GB", formatStorageBytes(2_147_483_648L))
        assertEquals("0 B", formatStorageBytes(-5))
    }

    @Test
    fun statsAndClearChildrenOnlyTouchTheGivenDirectory() {
        val root = Files.createTempDirectory("f300-storage-test").toFile()
        try {
            val target = File(root, "attachments").apply { mkdirs() }
            File(target, "a.bin").writeBytes(ByteArray(100))
            File(target, "nested").mkdirs()
            File(target, "nested/b.txt").writeText("hello")
            val keep = File(root, "keep.txt").apply { writeText("protected") }
            assertEquals(105L to 2, StorageManager.stats(target))
            val freed = StorageManager.clearChildren(target)
            assertTrue("freed should be at least the regular files", freed >= 105L)
            assertEquals(0L to 0, StorageManager.stats(target))
            assertTrue("target directory itself is kept", target.exists())
            assertTrue("sibling file is untouched", keep.exists() && keep.readText() == "protected")
            assertEquals(0L, StorageManager.clearChildren(File(root, "missing")))
        } finally {
            root.deleteRecursively()
        }
    }
}
