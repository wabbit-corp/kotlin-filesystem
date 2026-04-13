package one.wabbit.filesystem

internal actual fun platformLexicalPathStyle(): LexicalPathStyle =
    if (java.io.File.separatorChar == '\\') {
        LexicalPathStyle.WINDOWS
    } else {
        LexicalPathStyle.POSIX
    }
