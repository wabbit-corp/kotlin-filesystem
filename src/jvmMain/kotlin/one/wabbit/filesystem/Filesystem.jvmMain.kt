package one.wabbit.filesystem

import kotlinx.io.files.Path

internal actual object PlatformFilesystem {
    private val delegate = JvmFilesystemDelegate(desktopJvmFilesystemCapabilities())

    actual fun capabilities(): FilesystemCapabilities = delegate.capabilities()

    actual fun open(path: Path, options: OpenOptions): FileHandle = delegate.open(path, options)

    actual fun stat(
        path: Path,
        followSymlinks: Boolean,
    ): FileMetadata = delegate.stat(path, followSymlinks)

    actual fun createDirectory(path: Path) {
        delegate.createDirectory(path)
    }

    actual fun list(path: Path): List<Path> = delegate.list(path)

    actual fun createTempFile(
        directory: Path,
        prefix: String,
        suffix: String,
    ): Path = delegate.createTempFile(directory, prefix, suffix)

    actual fun move(
        source: Path,
        target: Path,
        replaceExisting: Boolean,
        atomic: Boolean,
    ) {
        delegate.move(source, target, replaceExisting, atomic)
    }

    actual fun syncDirectory(path: Path) {
        delegate.syncDirectory(path)
    }

    actual fun deleteLeaf(
        path: Path,
        ignoreMissing: Boolean,
    ) {
        delegate.deleteLeaf(path, ignoreMissing)
    }
}
