package com.walkingtogether.features.media

import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.StandardCopyOption
import java.util.UUID

/**
 * Files staged during a multipart upload before the metadata is validated.
 * The temp file lives under `{root}/.tmp` and is either moved into its final
 * `{root}/{userId}/{uuid}.{ext}` location or deleted.
 */
data class StagedUpload(
    val tempFile: Path,
    val sizeBytes: Long,
    val mimeType: String? = null,
)

/**
 * Binary media storage on the local filesystem.
 *
 * The database only keeps [storagePath] — a path relative to [root]
 * (`{userId}/{uuid}.{ext}`), so the root can be moved/reconfigured without
 * rewriting rows. File names are generated (never taken from client input) and
 * every resolved path is checked to stay inside [root], which makes path
 * traversal impossible even if a stored path were tampered with.
 *
 * Directories are created lazily on the first write, so constructing the
 * storage does not touch the filesystem (important for tests and health checks).
 */
class MediaStorage(rootPath: String) {

    val root: Path = Paths.get(rootPath).toAbsolutePath().normalize()

    /** Creates a new empty temp file under `{root}/.tmp`. */
    fun createTempFile(): Path {
        val tempDir = Files.createDirectories(root.resolve(TEMP_DIR_NAME))
        return Files.createTempFile(tempDir, "upload-", ".part")
    }

    /**
     * Moves [tempFile] to `{root}/{userId}/{uuid}.{ext}` and returns the relative
     * path to persist. The extension is sanitized; a bad one falls back to `bin`.
     */
    fun commit(tempFile: Path, userId: Long, extension: String): String {
        require(userId > 0) { "userId must be positive" }
        val safeExtension = extension.lowercase().takeIf { EXTENSION_REGEX.matches(it) } ?: "bin"
        val relativePath = "$userId/${UUID.randomUUID()}.$safeExtension"
        val target = resolve(relativePath)
            ?: error("Generated media path escaped the storage root")

        Files.createDirectories(target.parent)
        try {
            Files.move(tempFile, target, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(tempFile, target)
        }
        return relativePath
    }

    /**
     * Resolves a stored relative path against [root]. Returns `null` when the
     * result would leave the root (absolute paths, `..`, empty path).
     */
    fun resolve(relativePath: String): Path? = runCatching {
        val candidate = root.resolve(relativePath).normalize()
        if (candidate == root || !candidate.startsWith(root)) null else candidate
    }.getOrNull()

    /** Deletes a stored file; `false` for an invalid path or a missing file. */
    fun delete(relativePath: String): Boolean {
        val path = resolve(relativePath) ?: return false
        return runCatching { Files.deleteIfExists(path) }.getOrDefault(false)
    }

    /** Best-effort removal of a staged temp file (no-op once it was committed). */
    fun deleteTemp(tempFile: Path) {
        val normalized = tempFile.toAbsolutePath().normalize()
        if (!normalized.startsWith(root)) return
        runCatching { Files.deleteIfExists(normalized) }
    }

    private companion object {
        const val TEMP_DIR_NAME = ".tmp"
        val EXTENSION_REGEX = Regex("^[a-z0-9]{1,8}$")
    }
}
