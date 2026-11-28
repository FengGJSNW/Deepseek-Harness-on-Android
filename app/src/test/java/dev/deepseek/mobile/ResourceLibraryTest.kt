package dev.deepseek.mobile

import org.junit.Assert.*
import org.junit.Test

class ResourceLibraryTest {
    @Test
    fun classifiesGeneratedOfficeAndWebFilesWithoutOpeningThem() {
        assertEquals(LibraryKind.SLIDES, libraryKind("报告.PPTX", "application/octet-stream"))
        assertEquals(LibraryKind.SHEETS, libraryKind("data.csv", "text/csv"))
        assertEquals(LibraryKind.WEB, libraryKind("index.html", "text/html; charset=UTF-8"))
        assertEquals(LibraryKind.DOCUMENT, libraryKind("报告.pdf", "application/pdf"))
    }

    @Test
    fun mimeFallbackAndUnknownFilesStayAccessible() {
        assertEquals(LibraryKind.IMAGE, libraryKind("download", "image/webp"))
        assertEquals(
            LibraryKind.SHEETS,
            libraryKind(
                "download",
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
            ),
        )
        assertEquals(LibraryKind.OTHER, libraryKind("archive.zip", "application/zip"))
        assertEquals(LibraryKind.OTHER, libraryKind("", ""))
    }
}
