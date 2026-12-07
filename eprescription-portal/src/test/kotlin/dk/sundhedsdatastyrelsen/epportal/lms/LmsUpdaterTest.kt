package dk.sundhedsdatastyrelsen.epportal.lms

import com.sksamuel.hoplite.Secret
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.IOException
import java.nio.charset.Charset
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneOffset
import kotlin.io.path.copyTo
import kotlin.io.path.createDirectories
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** The LMS fixture in `src/test/resources/lms`, of 2025-04-03, serves as the FTP server's files. */
class LmsUpdaterTest {
    @TempDir
    lateinit var tempDir: Path

    private val fixture = Path.of("src/test/resources/lms")
    private val cp850 = Charset.forName("cp850")
    private val clock = Clock.fixed(LocalDate.of(2025, 4, 3).atStartOfDay().toInstant(ZoneOffset.UTC), ZoneOffset.UTC)

    private val lmsDirectory by lazy { tempDir.resolve("lms") }
    private val database by lazy { LmsDatabase.open(tempDir.resolve("lms.sqlite")) }

    /** Serves the files in [served], and records which were downloaded. */
    private inner class FakeSource(var served: Path = fixture) : LmsSource {
        val downloaded = mutableListOf<String>()
        var failure: Exception? = null

        override fun download(fileNames: List<String>, target: Path) {
            failure?.let { throw it }
            fileNames.forEach { served.resolve(it).copyTo(target.resolve(it)); downloaded += it }
        }
    }

    private fun updater(source: LmsSource?) = LmsUpdater(lmsDirectory, source, database, clock)

    /** A copy of the fixture, with another date, and [edit] done to it. */
    private fun fixtureOf(date: String, edit: (Path) -> Unit = {}): Path {
        val copy = tempDir.resolve("served-$date").createDirectories()
        fixture.listDirectoryEntries().forEach { Files.copy(it, copy.resolve(it.name)) }
        val system = copy.resolve(LmsSystemFile.FILE_NAME)
        system.writeText(system.readText(cp850).replace("20250403", date), cp850)
        edit(copy)
        return copy
    }

    /** The fixture as files that are already there, like after an earlier download. */
    private fun existingFiles(name: String = "20250403", from: Path = fixture) {
        val dir = lmsDirectory.resolve(name).createDirectories()
        from.listDirectoryEntries().forEach { Files.copy(it, dir.resolve(it.name), StandardCopyOption.REPLACE_EXISTING) }
    }

    private fun versions() = lmsDirectory.listDirectoryEntries().map { it.name }.sorted()

    @Test
    fun `the system file gives the date and the number of records in each file`() {
        val system = LmsSystemFile.read(fixture)
        assertEquals(LocalDate.of(2025, 4, 3), system.date)
        assertEquals(5, system.recordCounts["lms02.txt"])
        LmsFiles.FILES.forEach { assertEquals(system.recordCounts[it], LmsFiles.recordCount(fixture, it), it) }
    }

    @Test
    fun `without credentials or LMS files, it doesn't start`() {
        val e = assertFailsWith<IllegalStateException> { updater(source = null).initialize() }
        assertContains(e.message.orEmpty(), "no LMS FTP credentials")
    }

    @Test
    fun `without credentials, the LMS files that are there are loaded`() {
        existingFiles(name = "copied-by-hand")
        updater(source = null).initialize()
        assertEquals("Etindros 21", database.find("092937")?.name)
    }

    @Test
    fun `the LMS files are downloaded at startup, to a directory named by their date`() {
        val source = FakeSource()
        updater(source).initialize()
        assertEquals("Etindros 21", database.find("092937")?.name)
        assertEquals(listOf("20250403"), versions())
        assertEquals(listOf(LmsSystemFile.FILE_NAME) + LmsFiles.FILES, source.downloaded)
    }

    @Test
    fun `only the system file is downloaded when the LMS files are the newest`() {
        existingFiles()
        val source = FakeSource()
        updater(source).initialize()
        assertEquals(listOf(LmsSystemFile.FILE_NAME), source.downloaded)
        assertNotNull(database.find("092937"))
    }

    @Test
    fun `newer LMS files replace the older ones, and are loaded`() {
        val source = FakeSource()
        val updater = updater(source)
        updater.initialize()

        // In the new version, Etindros 21 is gone
        source.served = fixtureOf("20250417") { dir ->
            val lms02 = dir.resolve("lms02.txt")
            Files.write(lms02, Files.readAllLines(lms02, cp850).filterNot { it.contains("092937") }, cp850)
            val system = dir.resolve(LmsSystemFile.FILE_NAME)
            system.writeText(system.readText(cp850).replace("LMS02.txt   0100005", "LMS02.txt   0100004"), cp850)
        }
        updater.update()

        assertEquals(listOf("20250417"), versions())
        assertNull(database.find("092937"))
    }

    @Test
    fun `a download that doesn't match its system file is rejected, and the older files kept`() {
        existingFiles()
        val source = FakeSource(fixtureOf("20250417") { it.resolve("lms01.txt").writeText("") })
        val updater = updater(source)
        updater.initialize()
        updater.update()

        assertEquals(listOf("20250403"), versions())
        assertNotNull(database.find("092937"))
        assertFalse(versions().any { it.startsWith(".") }, "The download is cleaned up")
    }

    @Test
    fun `if the download fails, the LMS files that are there are used`() {
        existingFiles()
        val source = FakeSource().apply { failure = IOException("Connection refused") }
        updater(source).initialize()
        assertNotNull(database.find("092937"))
    }

    @Test
    fun `if the download fails and there are no LMS files, it doesn't start`() {
        val source = FakeSource().apply { failure = IOException("Connection refused") }
        val e = assertFailsWith<IllegalStateException> { updater(source).initialize() }
        assertContains(e.message.orEmpty(), "couldn't be downloaded")
    }

    @Test
    fun `credentials are both set or both not`() {
        assertFalse(LmsFtp.Config(username = "", password = Secret("")).hasCredentials)
        assert(LmsFtp.Config(username = "u", password = Secret("p")).hasCredentials)
        assertFailsWith<IllegalArgumentException> { LmsFtp.Config(username = "u").hasCredentials }
    }
}
