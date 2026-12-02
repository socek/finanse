package io.github.socek.finanse.data

import android.content.Context
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import kotlinx.coroutines.tasks.await
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** Dostęp do Google Drive: zgoda użytkownika i token na zakres drive.file. */
object GoogleDrive {
    /** Ten sam zakres co w aplikacji na komputer: tylko pliki utworzone przez aplikację. */
    const val SCOPE = "https://www.googleapis.com/auth/drive.file"

    fun request(): AuthorizationRequest =
        AuthorizationRequest.builder().setRequestedScopes(listOf(Scope(SCOPE))).build()

    /** Wynik z tokenem albo z prośbą o zgodę (hasResolution), którą pokazuje ekran. */
    suspend fun authorize(context: Context): AuthorizationResult =
        Identity.getAuthorizationClient(context).authorize(request()).await()

    /** Token bez pytania użytkownika; wyjątek, gdy trzeba ponownie dać zgodę. */
    suspend fun silentToken(context: Context): String {
        val result = try {
            authorize(context)
        } catch (error: Exception) {
            throw SyncException("Nie udało się połączyć z kontem Google: ${error.message}")
        }
        if (result.hasResolution()) {
            throw SyncException("Połącz ponownie z kontem Google w ustawieniach synchronizacji.")
        }
        return result.accessToken ?: throw SyncException("Google nie zwrócił dostępu do Dysku.")
    }
}

/** Folder synchronizacji na Dysku, ten sam, którego szuka po nazwie aplikacja na komputer. */
class DriveFolder private constructor(private val token: String, private val folderId: String) : SyncTransport {
    private val ids = mutableMapOf<String, String>()

    override fun list(): List<String> {
        val files = listFiles(token, "'$folderId' in parents and trashed = false")
        ids.clear()
        files.forEach { (id, name) -> ids[name] = id }
        return ids.keys.sorted()
    }

    private fun idOf(name: String): String {
        if (name !in ids) list()
        return ids[name] ?: throw SyncException("Na Dysku nie ma pliku $name.")
    }

    override fun download(name: String): ByteArray = request(token, "GET", "$FILES_URL/${idOf(name)}?alt=media")

    override fun upload(name: String, data: ByteArray) {
        val boundary = "finanse-${Sync.newId()}"
        val metadata = JSONObject().put("name", name).put("parents", JSONArray().put(folderId))
        val mime = if (name.endsWith(".json")) "application/json" else "application/x-sqlite3"
        val body = ByteArrayOutputStream().apply {
            write("--$boundary\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n$metadata\r\n".toByteArray())
            write("--$boundary\r\nContent-Type: $mime\r\n\r\n".toByteArray())
            write(data)
            write("\r\n--$boundary--\r\n".toByteArray())
        }.toByteArray()
        val response = request(token, "POST", "$UPLOAD_URL?uploadType=multipart&fields=id", body, "multipart/related; boundary=$boundary")
        ids[name] = JSONObject(response.toString(Charsets.UTF_8)).getString("id")
    }

    override fun delete(name: String) {
        request(token, "DELETE", "$FILES_URL/${idOf(name)}")
        ids.remove(name)
    }

    companion object {
        const val FOLDER_NAME = "Finanse – synchronizacja"
        private const val FOLDER_TYPE = "application/vnd.google-apps.folder"
        private const val FILES_URL = "https://www.googleapis.com/drive/v3/files"
        private const val UPLOAD_URL = "https://www.googleapis.com/upload/drive/v3/files"

        /** Znajduje folder po nazwie (najstarszy) albo go tworzy. */
        fun open(token: String): DriveFolder {
            val existing = listFiles(token, "name = '$FOLDER_NAME' and mimeType = '$FOLDER_TYPE' and trashed = false")
            val id = existing.firstOrNull()?.first ?: run {
                val body = JSONObject().put("name", FOLDER_NAME).put("mimeType", FOLDER_TYPE).toString().toByteArray()
                val response = request(token, "POST", "$FILES_URL?fields=id", body, "application/json; charset=UTF-8")
                JSONObject(response.toString(Charsets.UTF_8)).getString("id")
            }
            return DriveFolder(token, id)
        }

        /** Pary (id, nazwa) od najstarszych, ze wszystkich stron wyników. */
        private fun listFiles(token: String, query: String): List<Pair<String, String>> {
            val files = mutableListOf<Pair<String, String>>()
            var pageToken: String? = null
            do {
                var url = "$FILES_URL?q=${encode(query)}&fields=${encode("nextPageToken,files(id,name)")}" +
                    "&orderBy=createdTime&pageSize=1000"
                pageToken?.let { url += "&pageToken=${encode(it)}" }
                val json = JSONObject(request(token, "GET", url).toString(Charsets.UTF_8))
                val list = json.optJSONArray("files") ?: JSONArray()
                for (i in 0 until list.length()) {
                    val file = list.getJSONObject(i)
                    files.add(file.getString("id") to file.getString("name"))
                }
                pageToken = json.optString("nextPageToken").ifEmpty { null }
            } while (pageToken != null)
            return files
        }

        private fun encode(text: String) = URLEncoder.encode(text, "UTF-8")

        private fun request(
            token: String, method: String, url: String, body: ByteArray? = null, contentType: String? = null,
        ): ByteArray {
            val connection = try {
                URL(url).openConnection() as HttpURLConnection
            } catch (error: IOException) {
                throw SyncException("Brak połączenia z Google: ${error.message}")
            }
            try {
                connection.requestMethod = method
                connection.connectTimeout = 30_000
                connection.readTimeout = 60_000
                connection.setRequestProperty("Authorization", "Bearer $token")
                if (body != null) {
                    connection.doOutput = true
                    connection.setRequestProperty("Content-Type", contentType)
                    connection.setFixedLengthStreamingMode(body.size)
                    connection.outputStream.use { it.write(body) }
                }
                val status = connection.responseCode
                val stream = if (status < 300) connection.inputStream else connection.errorStream
                val response = stream?.use { it.readBytes() } ?: ByteArray(0)
                if (status == 401) throw SyncException("Dostęp do Google Drive wygasł. Połącz ponownie z kontem Google.")
                if (status >= 300) {
                    val detail = try {
                        JSONObject(response.toString(Charsets.UTF_8)).optJSONObject("error")?.optString("message")
                    } catch (_: Exception) {
                        null
                    }
                    throw SyncException("Dysk Google odpowiedział błędem $status${detail?.let { ": $it" } ?: ""}.")
                }
                return response
            } catch (error: IOException) {
                throw SyncException("Brak połączenia z Google: ${error.message}")
            } finally {
                connection.disconnect()
            }
        }
    }
}

/** Synchronizacja tej bazy przez Dysk; wywoływać w tle. */
class DriveSync(private val storage: Storage) {
    private val sync: Sync get() = storage.sync

    fun enabled(): Boolean = sync.group() != null

    fun lastSync(): String? = sync.lastSync()

    fun synchronize(token: String): SyncResult = sync.synchronize(DriveFolder.open(token))

    /** Zaczyna synchronizację od danych z telefonu; inne urządzenia muszą dołączyć. */
    fun start(token: String): String = sync.start(DriveFolder.open(token), storage.cacheDir)

    /** Zastępuje dane telefonu kopią z Dysku i od niej synchronizuje. */
    fun join(token: String): SyncResult {
        val folder = DriveFolder.open(token)
        val name = Sync.latestSnapshot(folder.list())
            ?: throw SyncException("Na Dysku nie ma jeszcze danych synchronizacji. Zacznij ją na komputerze albo tutaj.")
        storage.restore(ByteArrayInputStream(folder.download(name)))
        sync.joined()
        return sync.synchronize(folder)
    }

    fun leave() = sync.leave()
}
