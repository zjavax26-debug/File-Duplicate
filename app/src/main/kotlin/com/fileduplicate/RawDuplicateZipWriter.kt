package com.fileduplicate

import java.io.BufferedOutputStream
import java.io.Closeable
import java.util.zip.DeflaterOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.CRC32
import java.util.zip.Deflater

/**
 * Minimal streaming ZIP writer that deliberately permits repeated entry names.
 *
 * java.util.zip.ZipOutputStream rejects a second entry with an identical name.
 * This writer emits ZIP records directly, so identical paths can be repeated.
 * File contents are streamed and are never buffered as a whole file in memory.
 */
internal class RawDuplicateZipWriter(output: OutputStream) : Closeable {
    private data class Entry(
        val name: ByteArray,
        val crc32: Long,
        val compressedSize: Long,
        val uncompressedSize: Long,
        val localHeaderOffset: Long
    )

    private val out = CountingOutputStream(BufferedOutputStream(output, BUFFER_SIZE))
    private val entries = ArrayList<Entry>()
    private var finished = false

    fun addEntry(name: String, input: InputStream) {
        check(!finished) { "The ZIP archive has already been finalized." }
        require(entries.size < MAX_ENTRIES) { "The ZIP contains too many entries." }

        val safeName = rootFileName(name)
        val encodedName = safeName.toByteArray(Charsets.UTF_8)
        require(encodedName.isNotEmpty() && encodedName.size <= MAX_NAME_BYTES) {
            "The filename is too long for a ZIP entry."
        }

        val localOffset = out.bytesWritten
        requireClassicZipValue(localOffset, "The ZIP archive is too large.")
        val flags = FLAG_UTF8 or FLAG_DATA_DESCRIPTOR

        // Bit 3 signals that CRC and sizes follow the compressed data.
        writeU32(LOCAL_FILE_HEADER)
        writeU16(VERSION_20)
        writeU16(flags)
        writeU16(METHOD_DEFLATE)
        writeU16(DOS_TIME)
        writeU16(DOS_DATE)
        writeU32(0L)
        writeU32(0L)
        writeU32(0L)
        writeU16(encodedName.size)
        writeU16(0)
        out.write(encodedName)

        val dataStart = out.bytesWritten
        val checksum = CRC32()
        var uncompressedSize = 0L
        val deflater = Deflater(Deflater.DEFAULT_COMPRESSION, true)

        try {
            val compressedOutput = DeflaterOutputStream(out, deflater, BUFFER_SIZE, true)
            val buffer = ByteArray(BUFFER_SIZE)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                if (count == 0) continue
                checksum.update(buffer, 0, count)
                uncompressedSize += count.toLong()
                requireClassicZipValue(
                    uncompressedSize,
                    "A file exceeds the classic ZIP 4 GiB size limit."
                )
                compressedOutput.write(buffer, 0, count)
            }
            compressedOutput.finish()
        } finally {
            deflater.end()
        }

        val compressedSize = out.bytesWritten - dataStart
        requireClassicZipValue(
            compressedSize,
            "A compressed file exceeds the classic ZIP 4 GiB size limit."
        )

        writeU32(DATA_DESCRIPTOR)
        writeU32(checksum.value)
        writeU32(compressedSize)
        writeU32(uncompressedSize)

        entries.add(
            Entry(
                name = encodedName,
                crc32 = checksum.value,
                compressedSize = compressedSize,
                uncompressedSize = uncompressedSize,
                localHeaderOffset = localOffset
            )
        )
    }

    fun finish() {
        check(!finished) { "The ZIP archive has already been finalized." }
        require(entries.size <= MAX_ENTRIES) { "The ZIP contains too many entries." }

        val centralDirectoryOffset = out.bytesWritten
        requireClassicZipValue(centralDirectoryOffset, "The ZIP archive is too large.")

        entries.forEach { entry ->
            writeU32(CENTRAL_DIRECTORY_HEADER)
            writeU16(VERSION_20)
            writeU16(VERSION_20)
            writeU16(FLAG_UTF8 or FLAG_DATA_DESCRIPTOR)
            writeU16(METHOD_DEFLATE)
            writeU16(DOS_TIME)
            writeU16(DOS_DATE)
            writeU32(entry.crc32)
            writeU32(entry.compressedSize)
            writeU32(entry.uncompressedSize)
            writeU16(entry.name.size)
            writeU16(0)
            writeU16(0)
            writeU16(0)
            writeU16(0)
            writeU32(0L)
            writeU32(entry.localHeaderOffset)
            out.write(entry.name)
        }

        val centralDirectorySize = out.bytesWritten - centralDirectoryOffset
        requireClassicZipValue(centralDirectorySize, "The ZIP central directory is too large.")

        writeU32(END_OF_CENTRAL_DIRECTORY)
        writeU16(0)
        writeU16(0)
        writeU16(entries.size)
        writeU16(entries.size)
        writeU32(centralDirectorySize)
        writeU32(centralDirectoryOffset)
        writeU16(0)

        out.flush()
        finished = true
    }

    override fun close() {
        // Do not finalize a partial archive after an input/output error.
        out.close()
    }

    private fun rootFileName(value: String): String {
        val name = value.substringAfterLast('/').substringAfterLast('\\')
        require(
            name.isNotBlank() &&
                name != "." &&
                name != ".." &&
                name.indexOf(0.toChar()) < 0
        ) {
            "A selected file has an invalid filename."
        }
        return name
    }

    private fun writeU16(value: Int) {
        require(value in 0..0xFFFF)
        out.write(value and 0xFF)
        out.write((value ushr 8) and 0xFF)
    }

    private fun writeU32(value: Long) {
        require(value in 0L..UINT32_MAX) {
            "The ZIP exceeds the classic ZIP 4 GiB limit."
        }
        out.write((value and 0xFFL).toInt())
        out.write(((value ushr 8) and 0xFFL).toInt())
        out.write(((value ushr 16) and 0xFFL).toInt())
        out.write(((value ushr 24) and 0xFFL).toInt())
    }

    private fun requireClassicZipValue(value: Long, message: String) {
        require(value in 0L..UINT32_MAX) { message }
    }

    private class CountingOutputStream(output: OutputStream) : OutputStream() {
        private val delegate = output
        var bytesWritten: Long = 0
            private set

        override fun write(value: Int) {
            delegate.write(value)
            bytesWritten++
        }

        override fun write(buffer: ByteArray, offset: Int, length: Int) {
            delegate.write(buffer, offset, length)
            bytesWritten += length.toLong()
        }

        override fun flush() = delegate.flush()
        override fun close() = delegate.close()
    }

    private companion object {
        const val BUFFER_SIZE = 64 * 1024
        const val MAX_ENTRIES = 0xFFFF
        const val MAX_NAME_BYTES = 0xFFFF
        const val UINT32_MAX = 0xFFFF_FFFFL

        const val VERSION_20 = 20
        const val FLAG_DATA_DESCRIPTOR = 1 shl 3
        const val FLAG_UTF8 = 1 shl 11
        const val METHOD_DEFLATE = 8

        const val DOS_TIME = 0
        const val DOS_DATE = 0x0021

        const val LOCAL_FILE_HEADER = 0x04034B50L
        const val DATA_DESCRIPTOR = 0x08074B50L
        const val CENTRAL_DIRECTORY_HEADER = 0x02014B50L
        const val END_OF_CENTRAL_DIRECTORY = 0x06054B50L
    }
}
