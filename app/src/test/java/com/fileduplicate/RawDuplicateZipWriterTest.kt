package com.fileduplicate

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
import java.util.Collections
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream

class RawDuplicateZipWriterTest {
    @Test
    fun writesIdenticalEntryNamesAsSeparateFilesInTheSameRootFolder() {
        val archive = File.createTempFile("file-duplicate-", ".zip")
        val first = byteArrayOf(1, 2, 3, 4)
        val second = byteArrayOf(9, 8, 7)

        try {
            RawDuplicateZipWriter(FileOutputStream(archive)).use { writer ->
                writer.addEntry("image.png", ByteArrayInputStream(first))
                writer.addEntry("image.png", ByteArrayInputStream(second))
                writer.finish()
            }

            ZipFile(archive).use { zip ->
                val entries = Collections.list(zip.entries())
                assertEquals(2, entries.size)
                assertEquals("image.png", entries[0].name)
                assertEquals("image.png", entries[1].name)
                assertArrayEquals(first, zip.getInputStream(entries[0]).use { it.readBytes() })
                assertArrayEquals(second, zip.getInputStream(entries[1]).use { it.readBytes() })
            }
        } finally {
            archive.delete()
        }
    }

    @Test
    fun keepsUnicodeNamesAndStreamsPayloadsCorrectly() {
        val archive = File.createTempFile("file-duplicate-unicode-", ".zip")
        val payload = ByteArray(256 * 1024) { (it % 251).toByte() }

        try {
            RawDuplicateZipWriter(FileOutputStream(archive)).use { writer ->
                writer.addEntry("éxample.png", ByteArrayInputStream(payload))
                writer.finish()
            }

            ZipInputStream(archive.inputStream()).use { input ->
                val entry = input.nextEntry
                assertEquals("éxample.png", entry.name)
                assertArrayEquals(payload, input.readBytes())
                assertTrue(input.nextEntry == null)
            }
        } finally {
            archive.delete()
        }
    }
}
