package one.wabbit.filesystem

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.io.files.Path

class FilesystemPosixPathSemanticsTest {
    @Test
    fun posixPathsDoNotAdoptWindowsLexicalSemantics() {
        assertNull(parentOf(Path("a:b")))
        assertEquals("a:b", fileNameOf(Path("a:b")))
        assertEquals("a:b/c", childOf(Path("a:b"), "c").toString())
        assertEquals("foo\\bar", RelativePath.parse("foo\\bar").toString())
        assertEquals("a:b", EntryName.parse("a:b").toString())

        val plan = rootOpenPlan(Path("/tmp/a:b"))
        assertEquals("/", plan.basePath.toString())
        assertEquals("tmp/a:b", plan.relativePath.toString())
    }
}
