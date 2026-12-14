package dk.sundhedsdatastyrelsen.epportal.lms

import com.sksamuel.hoplite.Secret
import org.apache.commons.net.ftp.FTP
import org.apache.commons.net.ftp.FTPClient
import org.apache.commons.net.ftp.FTPReply
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration

/** Where [LmsUpdater] gets the LMS files from. */
fun interface LmsSource {
    /** Downloads the files, e.g. `lms01.txt`, into [target]. */
    fun download(fileNames: List<String>, target: Path)
}

/** The LMS files on ftp.medicinpriser.dk. The newest files are in `/LMS/NYESTE`. */
class LmsFtp(private val config: Config) : LmsSource {
    data class Config(
        val host: String = "ftp.medicinpriser.dk",
        val port: Int = 21,
        val directory: String = "/LMS/NYESTE",
        /** Empty when not set. */
        val username: String = "",
        /** Empty when not set. */
        val password: Secret = Secret(""),
    ) {
        /** Without credentials the LMS files aren't downloaded. Having only one of them is an error. */
        val hasCredentials: Boolean
            get() {
                val has = listOf(username, password.value).map { it.isNotBlank() }
                require(has[0] == has[1]) { "Set both the LMS FTP username and password, or neither" }
                return has[0]
            }
    }

    override fun download(fileNames: List<String>, target: Path) {
        val ftp = FTPClient().apply {
            connectTimeout = TIMEOUT.toMillis().toInt()
            defaultTimeout = TIMEOUT.toMillis().toInt()
            dataTimeout = TIMEOUT
        }
        try {
            ftp.connect(config.host, config.port)
            if (!FTPReply.isPositiveCompletion(ftp.replyCode)) throw ftp.ftpError("connect to")
            if (!ftp.login(config.username, config.password.value)) throw ftp.ftpError("log in to")
            ftp.enterLocalPassiveMode()
            // The files are cp850 with CRLF, and are read as such
            ftp.setFileType(FTP.BINARY_FILE_TYPE)
            for (fileName in fileNames) {
                val ok = Files.newOutputStream(target.resolve(fileName)).use { out ->
                    ftp.retrieveFile("${config.directory}/$fileName", out)
                }
                if (!ok) throw ftp.ftpError("download $fileName from")
            }
            ftp.logout()
        } finally {
            if (ftp.isConnected) runCatching { ftp.disconnect() }
        }
    }

    private fun FTPClient.ftpError(what: String) =
        IOException("Could not $what ${config.host}:${config.port}: ${replyString?.trim()}")

    private companion object {
        val TIMEOUT: Duration = Duration.ofMinutes(1)
    }
}
