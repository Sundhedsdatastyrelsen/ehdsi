package dk.sundhedsdatastyrelsen.epportal.lms

import dk.sundhedsdatastyrelsen.epportal.logger
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.time.Clock
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.io.path.exists
import kotlin.io.path.isDirectory
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours

/**
 * Keeps the LMS files in [directory] up to date from [source], and [database] up to date with the files.
 *
 * Each version of the files is a subdirectory of [directory] with the files and their `system.txt`, and the newest
 * by the date in `system.txt` is used. A download is written to a temporary subdirectory, checked against its
 * `system.txt`, and then moved in place, so a failed download never replaces good files. When a new version is in
 * place the older ones are deleted. The subdirectories are named by their date, but the name doesn't matter: LMS files
 * can be copied into e.g. `data/lms/manual/` by hand.
 *
 * Without a [source] (no FTP credentials) the files that are there are used, and never updated.
 */
class LmsUpdater(
    private val directory: Path,
    private val source: LmsSource?,
    private val database: LmsDatabase,
    private val clock: Clock = Clock.systemDefaultZone(),
) {
    data class Config(
        /** Where the LMS files are kept. */
        val directory: String = "data/lms",
        /** Rebuilt from the LMS files at startup and at every update. */
        val database: String = "data/lms.sqlite",
        val ftp: LmsFtp.Config = LmsFtp.Config(),
        /**
         * How often to look for new LMS files. Looking is downloading `system.txt`, and the rest only when there is
         * a newer version. LMS is updated every other week. The database is also rebuilt, to leave out the packages
         * that are withdrawn by then.
         */
        val updateInterval: Duration = 6.hours,
    )

    /** A version of the LMS files. */
    data class Version(val path: Path, val date: LocalDate)

    /**
     * Downloads new LMS files if there are any, and loads the newest into the database. To be called at startup.
     *
     * @throws IllegalStateException if there are no LMS files, so the server doesn't start without them
     */
    @Synchronized
    fun initialize() {
        val existing = newest()
        if (source == null) {
            if (existing == null) fail("There are no LMS files in $directory, and no LMS FTP credentials to get them")
            log.warn(
                "No LMS FTP credentials, so the LMS files are not updated. Using the LMS files of {} in {}",
                existing.date, existing.path,
            )
        } else {
            try {
                download()
            } catch (e: Exception) {
                if (existing == null) fail("There are no LMS files in $directory, and they couldn't be downloaded", e)
                log.warn("Couldn't download LMS files. Using the LMS files of {} in {}", existing.date, existing.path, e)
            }
        }
        load()
    }

    /** Downloads new LMS files if there are any, and reloads the database. Failures are logged. */
    @Synchronized
    fun update() {
        try {
            if (source != null) download()
            load()
        } catch (e: Exception) {
            log.error("Couldn't update LMS. The LMS data is unchanged.", e)
        }
    }

    /** Calls [update] every [interval], on a daemon thread. */
    fun schedule(interval: Duration) {
        val executor = Executors.newSingleThreadScheduledExecutor { runnable ->
            Thread(runnable, "lms-updater").apply { isDaemon = true }
        }
        val millis = interval.inWholeMilliseconds
        executor.scheduleWithFixedDelay(::update, millis, millis, TimeUnit.MILLISECONDS)
    }

    /** The newest version of the LMS files, or null if there are none. */
    fun newest(): Version? {
        if (!directory.isDirectory()) return null
        return directory.listDirectoryEntries()
            .filter { it.isDirectory() && !it.name.startsWith(".") }
            .mapNotNull { path ->
                runCatching { Version(path, LmsSystemFile.read(path).date) }
                    .onFailure { log.warn("Ignoring {}, which has no readable {}", path, LmsSystemFile.FILE_NAME, it) }
                    .getOrNull()
            }
            .maxByOrNull { it.date }
    }

    private fun load() {
        val version = newest() ?: error("There are no LMS files in $directory")
        val packages = LmsFiles.read(version.path, LocalDate.now(clock))
        check(packages.isNotEmpty()) { "There are no packages in the LMS files in ${version.path}" }
        database.replaceAll(packages)
        log.info("Loaded {} packages from the LMS files of {} in {}", packages.size, version.date, version.path)
    }

    /** Downloads the LMS files if they are newer than the newest version there is. */
    @OptIn(ExperimentalPathApi::class)
    private fun download() {
        val source = checkNotNull(source)
        Files.createDirectories(directory)
        // Left by a download that was interrupted
        directory.listDirectoryEntries(".download-*").forEach { it.deleteRecursively() }

        val download = Files.createTempDirectory(directory, ".download-")
        try {
            source.download(listOf(LmsSystemFile.FILE_NAME), download)
            val system = LmsSystemFile.read(download)
            val existing = newest()
            if (existing != null && !system.date.isAfter(existing.date)) {
                log.info("The LMS files of {} in {} are the newest", existing.date, existing.path)
                return
            }

            source.download(LmsFiles.FILES, download)
            for (file in LmsFiles.FILES) {
                val expected = system.recordCounts[file]
                    ?: throw IllegalStateException("$file isn't in the downloaded ${LmsSystemFile.FILE_NAME}")
                val actual = LmsFiles.recordCount(download, file)
                check(actual == expected) { "The downloaded $file has $actual records, and should have $expected" }
            }

            val target = directory.resolve(system.date.format(DateTimeFormatter.BASIC_ISO_DATE))
            // Only if it has no system.txt, since it would have been newest() otherwise
            if (target.exists()) target.deleteRecursively()
            Files.move(download, target, StandardCopyOption.ATOMIC_MOVE)
            log.info("Downloaded the LMS files of {} to {}", system.date, target)

            directory.listDirectoryEntries()
                .filter { it.isDirectory() && it != target && !it.name.startsWith(".") }
                .forEach {
                    log.info("Deleting the older LMS files in {}", it)
                    it.deleteRecursively()
                }
        } finally {
            if (download.exists()) download.deleteRecursively()
        }
    }

    private fun fail(message: String, cause: Exception? = null): Nothing {
        log.error(message, cause)
        throw IllegalStateException(message, cause)
    }

    companion object {
        private val log = logger()

        /** Opens the database, loads it (see [initialize]), and schedules updates. */
        fun start(config: Config): LmsDatabase {
            val database = LmsDatabase.open(Path.of(config.database))
            val source = if (config.ftp.hasCredentials) LmsFtp(config.ftp) else null
            LmsUpdater(Path.of(config.directory), source, database).apply {
                initialize()
                schedule(config.updateInterval)
            }
            return database
        }
    }
}
