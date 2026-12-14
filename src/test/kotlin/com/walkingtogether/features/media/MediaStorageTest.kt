package com.walkingtogether.features.media

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MediaStorageTest {

    private lateinit var tempDir: Path
    private lateinit var storage: MediaStorage

    @BeforeTest
    fun setUp() {
        tempDir = Files.createTempDirectory("wt-media-storage-test-")
        storage = MediaStorage(tempDir.toString())
    }

    @AfterTest
    fun tearDown() {
        tempDir.toFile().deleteRecursively()
    }

    @Test
    fun `resolve rejects paths escaping the storage root`() {
        assertNull(storage.resolve("../outside.jpg"))
        assertNull(storage.resolve("1/../../outside.jpg"))
        assertNull(storage.resolve("/etc/passwd"))
        assertNull(storage.resolve(""))
        assertFalse(storage.delete("../outside.jpg"))

        val inside = storage.resolve("1/file.jpg")
        assertTrue(inside != null && inside.startsWith(storage.root))
    }

    @Test
    fun `commit generates uuid name with sanitized extension and creates user directory`() {
        val temp = storage.createTempFile()
        Files.writeString(temp, "data")

        val relative = storage.commit(temp, 42L, "../../exe")
        assertTrue(relative.matches(Regex("42/[0-9a-f-]{36}\\.bin")), relative)
        assertFalse(Files.exists(temp))

        val file = storage.resolve(relative)!!
        assertEquals("data", Files.readString(file))
        assertTrue(storage.delete(relative))
        assertFalse(Files.exists(file))
    }

    @Test
    fun `deleteTemp refuses paths outside the root and leaves them intact`() {
        val outside = Files.createTempFile("wt-media-outside-", ".txt")
        try {
            Files.writeString(outside, "keep")
            storage.deleteTemp(outside)
            assertTrue(Files.exists(outside))
        } finally {
            Files.deleteIfExists(outside)
        }
    }
}
