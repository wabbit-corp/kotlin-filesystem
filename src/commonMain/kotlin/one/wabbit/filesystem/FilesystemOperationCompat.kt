package one.wabbit.filesystem

@Deprecated("Compatibility shim only. Use fromLegacyLabel instead.")
fun FilesystemOperation.Companion.fromLabel(label: String?): FilesystemOperation = fromLegacyLabel(label)
