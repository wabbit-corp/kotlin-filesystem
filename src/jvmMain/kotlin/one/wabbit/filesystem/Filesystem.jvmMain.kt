package one.wabbit.filesystem

import kotlinx.io.files.Path

internal actual object PlatformFilesystem {
    private val delegate =
        JvmFilesystemDelegate(
            capabilities = desktopJvmFilesystemCapabilities(),
            metadataPreservationCapabilities = desktopJvmMetadataPreservationCapabilities(),
        )

    actual fun capabilities(): FilesystemCapabilities = delegate.capabilities()

    actual fun metadataPreservationCapabilities(): MetadataPreservationCapabilities =
        delegate.metadataPreservationCapabilities()

    actual fun tempDirectory(): Path = delegate.tempDirectory()

    actual fun openRejectingSymlinksInPathOrNull(
        path: Path,
        options: OpenOptions,
    ): FileHandle? = null

    actual fun openDirectory(
        path: Path,
        followSymlinks: Boolean,
    ): DirectoryHandle = delegate.openDirectory(path, followSymlinks)

    actual fun openDirectoryRejectingSymlinksInPathOrNull(
        path: Path,
        followSymlinks: Boolean,
    ): DirectoryHandle? = null

    actual fun open(path: Path, options: OpenOptions): FileHandle = delegate.open(path, options)

    actual fun createAtomicReplaceTempFile(
        directory: Path,
        prefix: String,
        suffix: String,
        creationAttributes: CreationAttributes,
    ): AtomicReplaceTempFile = delegate.createAtomicReplaceTempFile(directory, prefix, suffix, creationAttributes)

    actual fun openAtomicAppend(
        path: Path,
        create: Boolean,
        followSymlinks: Boolean,
        creationAttributes: CreationAttributes,
    ): AtomicAppendingFileHandle = delegate.openAtomicAppend(path, create, followSymlinks, creationAttributes)

    actual fun openAtomicAppendRejectingSymlinksInPathOrNull(
        path: Path,
        create: Boolean,
        followSymlinks: Boolean,
        creationAttributes: CreationAttributes,
    ): AtomicAppendingFileHandle? = null

    actual fun stat(
        path: Path,
        followSymlinks: Boolean,
    ): FileMetadata = delegate.stat(path, followSymlinks)

    actual fun sameFile(
        first: Path,
        second: Path,
        followSymlinks: Boolean,
    ): Boolean = delegate.sameFile(first, second, followSymlinks)

    actual fun setTimestamps(
        path: Path,
        update: FileTimestampUpdate,
        followSymlinks: Boolean,
    ) {
        delegate.setTimestamps(path, update, followSymlinks)
    }

    actual fun setPosixPermissions(
        path: Path,
        permissions: PosixPermissions,
        followSymlinks: Boolean,
    ) {
        delegate.setPosixPermissions(path, permissions, followSymlinks)
    }

    actual fun setDosAttributes(
        path: Path,
        attributes: DosFileAttributes,
        followSymlinks: Boolean,
    ) {
        delegate.setDosAttributes(path, attributes, followSymlinks)
    }

    actual fun createDirectory(
        path: Path,
        creationAttributes: CreationAttributes,
    ) {
        delegate.createDirectory(path, creationAttributes)
    }

    actual fun listEach(
        path: Path,
        emit: (Path) -> Unit,
    ) {
        delegate.listEach(path, emit)
    }

    actual fun createTempFile(
        directory: Path,
        prefix: String,
        suffix: String,
        creationAttributes: CreationAttributes,
    ): Path = delegate.createTempFile(directory, prefix, suffix, creationAttributes)

    actual fun createTempDirectory(
        directory: Path,
        prefix: String,
        suffix: String,
        creationAttributes: CreationAttributes,
    ): Path = delegate.createTempDirectory(directory, prefix, suffix, creationAttributes)

    actual fun createSymbolicLink(
        link: Path,
        target: Path,
        targetIsDirectory: Boolean?,
    ) {
        delegate.createSymbolicLink(link, target, targetIsDirectory)
    }

    actual fun readLinkInfo(path: Path): LinkInfo = delegate.readLinkInfo(path)

    actual fun readLink(path: Path): Path = delegate.readLink(path)

    actual fun createHardLink(
        link: Path,
        existing: Path,
    ) {
        delegate.createHardLink(link, existing)
    }

    actual fun createLinkFromInfo(
        link: Path,
        info: LinkInfo,
    ) {
        delegate.createLinkFromInfo(link, info)
    }

    actual fun copyFileMetadata(
        source: Path,
        target: Path,
        followSourceSymlinks: Boolean,
        followTargetSymlinks: Boolean,
        sourceMetadataSnapshot: FileMetadata?,
        preservation: MetadataPreservationProfile,
    ): MetadataPreservationProfile =
        delegate.copyFileMetadata(
            source,
            target,
            followSourceSymlinks,
            followTargetSymlinks,
            sourceMetadataSnapshot,
            preservation,
        )

    actual fun copyFileMetadataToOpenHandle(
        source: Path,
        sourceHandle: ReadableFileHandle?,
        target: Path,
        targetHandle: WritableFileHandle,
        followSourceSymlinks: Boolean,
        sourceMetadataSnapshot: FileMetadata?,
        preservation: MetadataPreservationProfile,
    ): MetadataPreservationProfile? =
        delegate.copyFileMetadataToOpenHandle(
            source,
            sourceHandle,
            target,
            targetHandle,
            followSourceSymlinks,
            sourceMetadataSnapshot,
            preservation,
        )

    actual fun cloneFileToOpenHandle(
        source: Path,
        sourceHandle: ReadableFileHandle,
        target: Path,
        targetHandle: WritableFileHandle,
    ): Boolean = delegate.cloneFileToOpenHandle(source, sourceHandle, target, targetHandle)

    actual fun fastCopyFileToOpenHandle(
        source: Path,
        sourceHandle: ReadableFileHandle,
        target: Path,
        targetHandle: WritableFileHandle,
    ): CopyResult? = delegate.fastCopyFileToOpenHandle(source, sourceHandle, target, targetHandle)

    actual fun sparseCopyFileToOpenHandle(
        source: Path,
        sourceHandle: ReadableFileHandle,
        target: Path,
        targetHandle: WritableFileHandle,
        bufferSize: Int,
    ): CopyResult? = null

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
