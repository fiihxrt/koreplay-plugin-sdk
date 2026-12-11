package com.github.tvbox.osc.mobile.ext.catzip

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class CatZipImporterTest {

    private fun zipOf(vararg entries: Pair<String, String>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            for ((name, content) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(content.toByteArray())
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun validZip(): ByteArray {
        val index = "module.exports={start(){}}"
        val config = "module.exports={}"
        return zipOf(
            "index.js" to index,
            "index.config.js" to config,
            "index.js.md5" to CatZipImporter.md5Hex(index.toByteArray()) + "\n",
            "index.config.js.md5" to CatZipImporter.md5Hex(config.toByteArray()) + "\n",
        )
    }

    @Test fun importsValidPackageWithMd5() {
        val dir = Files.createTempDirectory("catzip").toFile()
        val target = File(dir, "cat-source")
        val bytes = validZip()
        val result = CatZipImporter.importZip({ ByteArrayInputStream(bytes) }, target) {}
        assertTrue(result.md5Checked)
        assertEquals(4, result.files.size)
        assertTrue(File(target, "index.js").isFile)
    }

    @Test fun rejectsMd5Mismatch() {
        val dir = Files.createTempDirectory("catzip").toFile()
        val bytes = zipOf(
            "index.js" to "x", "index.config.js" to "y",
            "index.js.md5" to "00000000000000000000000000000000\n",
        )
        try {
            CatZipImporter.importZip({ ByteArrayInputStream(bytes) }, File(dir, "cat-source")) {}
            fail("应因 md5 不一致被拒绝")
        } catch (e: CatZipImporter.ImportException) {
            assertTrue(e.message!!.contains("校验失败"))
        }
    }

    @Test fun rejectsMissingAndDuplicateAndTraversal() {
        val dir = Files.createTempDirectory("catzip").toFile()
        for (bytes in listOf(
            zipOf("index.js" to "x"),
            zipOf("a/index.js" to "x", "b/index.js" to "y", "a/index.config.js" to "z"),
            zipOf("../index.js" to "x", "index.config.js" to "y"),
        )) {
            try {
                CatZipImporter.importZip({ ByteArrayInputStream(bytes) }, File(dir, "cat-source")) {}
                fail("应被拒绝")
            } catch (e: CatZipImporter.ImportException) {
                // expected
            }
        }
    }
}
