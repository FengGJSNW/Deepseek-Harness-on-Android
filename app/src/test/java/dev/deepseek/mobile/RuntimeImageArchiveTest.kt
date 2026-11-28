package dev.deepseek.mobile

import dev.deepseek.mobile.runtime.*
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RuntimeImageArchiveTest {
    @Test
    fun liteCatalogContainsEveryCommonPackage() {
        val catalog = JSONObject(File("src/main/assets/runtime-images.json").readText())
        val files = catalog.getJSONObject("packages").getJSONObject("alpine").getJSONObject("files")
        val names = files.keys().asSequence().toList()
        for (pkg in COMMON_TOOL_PACKAGES.split(' ')) {
            val archive = Regex("""base-(main|community)-${Regex.escape(pkg)}-[0-9].*\.apk""")
            assertTrue("Lite ZIP 缺少 $pkg", names.any(archive::matches))
        }
    }

    @get:Rule val temporary = TemporaryFolder()
    private val expected = "verified image".toByteArray()
    private val spec =
        RuntimeArtifacts.Artifact(
            "root.tar.gz",
            "",
            MessageDigest.getInstance("SHA-256").digest(expected).joinToString("") {
                "%02x".format(it)
            },
            expected.size.toLong(),
        )
    private val image = RuntimeImagePackage("light", "test", spec.name, listOf(spec))

    private fun archive(
        data: ByteArray = expected,
        extra: String? = null,
        missing: Boolean = false,
        falseHash: Boolean = false,
        archiveImage: RuntimeImagePackage = image,
        declaredExtra: RuntimeArtifacts.Artifact? = null,
    ): ByteArray {
        val metadata =
            JSONObject()
                .put("format", "dsha-sandbox-image")
                .put("schema", 1)
                .put("kind", archiveImage.kind)
                .put("release", archiveImage.release)
                .put("image", archiveImage.image)
                .put(
                    "files",
                    JSONObject()
                        .put(
                            spec.name,
                            JSONObject()
                                .put("bytes", spec.bytes)
                                .put("sha256", if (falseHash) "0".repeat(64) else spec.sha256),
                        ),
                )
        declaredExtra?.let { extraSpec ->
            metadata
                .getJSONObject("files")
                .put(
                    extraSpec.name,
                    JSONObject().put("bytes", extraSpec.bytes).put("sha256", extraSpec.sha256),
                )
        }
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { out ->
            fun entry(name: String, body: ByteArray) {
                out.putNextEntry(ZipEntry(name))
                out.write(body)
                out.closeEntry()
            }
            entry("manifest.json", metadata.toString().toByteArray())
            if (!missing) entry(spec.name, data)
            if (extra != null) entry(extra, expected)
        }
        return bytes.toByteArray()
    }

    @Test
    fun validArchiveIsVerifiedAgainstTrustedCatalog() = runBlocking {
        val staging = temporary.newFolder()
        assertEquals(image, unpackRuntimeImage(archive().inputStream(), listOf(image), staging))
        assertArrayEquals(expected, File(staging, spec.name).readBytes())
    }

    @Test
    fun legacyAlpineArchiveIsAcceptedButIncompleteNewArchiveIsRejected() = runBlocking {
        val extra = spec.copy(name = "base-main-APKINDEX.tar.gz")
        val current = RuntimeImagePackage("alpine", "test", spec.name, listOf(spec, extra))
        val legacy = current.copy(files = listOf(spec))
        val imported =
            unpackRuntimeImage(
                archive(archiveImage = legacy).inputStream(),
                listOf(current),
                temporary.newFolder(),
            )
        assertEquals(legacy, imported)
        assertTrue(
            runCatching {
                unpackRuntimeImage(
                    archive(archiveImage = current, declaredExtra = extra).inputStream(),
                    listOf(current),
                    temporary.newFolder(),
                )
            }
                .isFailure,
        )
        assertTrue(
            runCatching {
                unpackRuntimeImage(
                    archive(archiveImage = legacy, falseHash = true).inputStream(),
                    listOf(current),
                    temporary.newFolder(),
                )
            }
                .isFailure,
        )
    }

    @Test
    fun changedPayloadAndForgedManifestAreRejected() = runBlocking {
        assertTrue(
            runCatching {
                unpackRuntimeImage(
                    archive("invalid image!".toByteArray()).inputStream(),
                    listOf(image),
                    temporary.newFolder(),
                )
            }
                .isFailure,
        )
        assertTrue(
            runCatching {
                unpackRuntimeImage(
                    archive(falseHash = true).inputStream(),
                    listOf(image),
                    temporary.newFolder(),
                )
            }
                .isFailure,
        )
    }

    @Test
    fun missingEntriesAndPathTraversalAreRejected() = runBlocking {
        assertTrue(
            runCatching {
                unpackRuntimeImage(
                    archive(missing = true).inputStream(),
                    listOf(image),
                    temporary.newFolder(),
                )
            }
                .isFailure,
        )
        assertTrue(
            runCatching {
                unpackRuntimeImage(
                    archive(extra = "../outside").inputStream(),
                    listOf(image),
                    temporary.newFolder(),
                )
            }
                .isFailure,
        )
        assertFalse(File(temporary.root, "outside").exists())
    }

    @Test
    fun expandedPayloadCannotExceedPinnedLength() = runBlocking {
        assertTrue(
            runCatching {
                unpackRuntimeImage(
                    archive(ByteArray(200000)).inputStream(),
                    listOf(image),
                    temporary.newFolder(),
                )
            }
                .isFailure,
        )
    }
}
