package io.smileinspector.cacheservice.storage

import io.ktor.server.application.ApplicationEnvironment
import io.ktor.util.logging.KtorSimpleLogger
import io.smileinspector.cacheservice.repository.FilesRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.URLEncoder
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID

object LocalFileStorage {
    private val log = KtorSimpleLogger(this.javaClass.simpleName)

    private var localHost: String = "localhost"
    private var localCacheFolder: String = "SmileInspectorFiles"
    private var localPort: Int = 33233
    private var baseDir: String = ""
    private var fileBufferSize: Int = 64 * 1024 * 4
    private val filesRepository = FilesRepository
    private const val LOCAL_CASE_FOLDERS = "case-folders"
    private const val DATA_DIR_ENV = "LCS_DATA_DIR"
    private const val CASE_FOLDERS_DIR_ENV = "LCS_CASE_FOLDERS_DIR"
    private const val PARTIAL_FILE_SUFFIX = ".~part"

    fun init(env: ApplicationEnvironment) {
        val config = env.config
        localHost = config.propertyOrNull("io.smileinspector.cacheservice.host")?.getString() ?: localHost
        localCacheFolder = config.propertyOrNull("io.smileinspector.cacheservice.localCacheFolder")?.getString() ?: localCacheFolder
        localPort = config.propertyOrNull("ktor.deployment.port")?.getString()?.toIntOrNull() ?: localPort
        fileBufferSize = config.propertyOrNull("io.smileinspector.cacheservice.fileBufferSizeBytes")
            ?.getString()?.toIntOrNull()?.coerceAtLeast(1024) ?: fileBufferSize
        baseDir = ensureBaseDir()
        val oldCaseFoldersDir = File(baseDir, LOCAL_CASE_FOLDERS)
        if (caseFoldersDir() != oldCaseFoldersDir) oldCaseFoldersDir.deleteRecursively()
        log.info("LocalFileStorage configured with baseDir=$baseDir, caseFoldersDir=${caseFoldersDir()}, bufferSize=$fileBufferSize and base http://$localHost:$localPort")
    }

    suspend fun deleteCaseDirectory(caseId: String): Boolean = withContext(Dispatchers.IO) {
        val baseDir = createAndGetLocalDirectory()
        val caseDir = File(baseDir, caseId)
        try {
            getLocalCaseFolder(caseId).deleteRecursively()
            if (!caseDir.exists()) {
                return@withContext false
            }
            val deleted = caseDir.deleteRecursively()
            if (!deleted) {
                log.warn("Failed to delete case directory for case=$caseId at ${caseDir.absolutePath}")
            }
            return@withContext deleted
        } catch (e: Exception) {
            log.warn("Exception while deleting case directory for case=$caseId: ${e.message}")
            return@withContext false
        }
    }

    suspend fun caseSizeBytes(caseId: String): Long = withContext(Dispatchers.IO) {
        val caseDir = File(createAndGetLocalDirectory(), caseId)
        listOf(caseDir, getLocalCaseFolder(caseId)).sumOf { dir ->
            dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        }
    }

    fun getLocalCaseFolder(caseId: String): File = File(caseFoldersDir(), caseId)

    private fun caseFoldersDir(): File =
        System.getenv(CASE_FOLDERS_DIR_ENV)?.takeIf { it.isNotBlank() }?.let { File(it).absoluteFile }
            ?: File(createAndGetLocalDirectory(), LOCAL_CASE_FOLDERS)

    suspend fun fillLocalCaseFolder(caseId: String, fileKeys: List<String>): File = withContext(Dispatchers.IO) {
        val baseDir = createAndGetLocalDirectory()
        val localCaseFolder = getLocalCaseFolder(caseId).canonicalFile
        localCaseFolder.deleteRecursively()
        localCaseFolder.mkdirs()
        fileKeys.forEach { key ->
            val source = File(formFullFilePath(baseDir, caseId, key))
            val target = File(localCaseFolder, key).canonicalFile
            if (!source.exists() || !target.startsWith(localCaseFolder)) {
                log.warn("Skipping copy to local case folder for case=$caseId key='$key': source missing or target outside local case folder")
                return@forEach
            }
            try {
                source.copyTo(target, overwrite = true)
            } catch (e: Exception) {
                log.warn("Failed to copy case=$caseId key='$key': ${e.message}")
            }
        }
        localCaseFolder
    }

    fun createAndGetLocalDirectory(): String = baseDir.ifEmpty { ensureBaseDir() }

    internal fun resolveBaseDir(dataDirOverride: String?, userHome: String): File {
        val homeDir = File(userHome, localCacheFolder).absoluteFile
        val dataDir = dataDirOverride?.takeIf { it.isNotBlank() }?.let { File(it).absoluteFile } ?: return homeDir
        if (dataDir != homeDir && !dataDir.exists() && homeDir.isDirectory) {
            try {
                dataDir.parentFile?.mkdirs()
                Files.move(homeDir.toPath(), dataDir.toPath())
                log.info("Moved data directory from $homeDir to $dataDir")
            } catch (e: Exception) {
                log.warn("Failed to move data directory from $homeDir to $dataDir, starting with an empty one: ${e.message}")
            }
        }
        return dataDir
    }

    fun resetBaseDirForTest() {
        baseDir = ""
    }

    private fun ensureBaseDir(): String {
        val smileInspectorDir = resolveBaseDir(System.getenv(DATA_DIR_ENV), System.getProperty("user.home"))
        if (!smileInspectorDir.exists()) {
            if (smileInspectorDir.mkdirs()) {
                log.info("Created directory: ${smileInspectorDir.absolutePath}")
            } else {
                log.warn("Failed to create directory: ${smileInspectorDir.absolutePath}")
            }
        }
        return smileInspectorDir.absolutePath
    }

    fun getFileByKey(caseId: String, fileKey: String): File {
        val baseDir = createAndGetLocalDirectory()
        return File(formFullFilePath(baseDir, caseId, fileKey))
    }

    suspend fun getFileByUid(caseId: String, fileUid: UUID): File {
        val baseDir = createAndGetLocalDirectory()
        val fileEntity = filesRepository.findByCaseIdAndUid(caseId, fileUid)
        if (fileEntity != null) {
            return File(formFullFilePath(baseDir, caseId, fileEntity.key))
        }
        throw IllegalStateException("File not found: $fileUid, caseId: $caseId")
    }


    suspend fun readFileToStream(targetFile: File, output: OutputStream) = withContext(Dispatchers.IO) {
        targetFile.inputStream().use { input ->
            input.copyTo(output, bufferSize = fileBufferSize)
        }
    }

    suspend fun saveFileFromStream(caseId: String, fileKey: String, input: InputStream): FileInfo = withContext(Dispatchers.IO) {
        val baseDir = createAndGetLocalDirectory()
        val targetFile = File(formFullFilePath(baseDir, caseId, fileKey))
        targetFile.parentFile?.let { parent ->
            if (!parent.exists()) parent.mkdirs()
        }
        val digest = MessageDigest.getInstance("SHA-256")
        var total = 0L
        val buffer = ByteArray(fileBufferSize)
        val tempFile = Files.createTempFile(targetFile.parentFile.toPath(), "", PARTIAL_FILE_SUFFIX)

        try {
            Files.newOutputStream(tempFile).use { output ->
                input.use { ins ->
                    var read: Int
                    while (ins.read(buffer).also { read = it } != -1) {
                        output.write(buffer, 0, read)
                        digest.update(buffer, 0, read)
                        total += read
                    }
                    output.flush()
                }
            }
            replaceWith(tempFile, targetFile.toPath())
        } finally {
            Files.deleteIfExists(tempFile)
        }

        val checksum = Base64.getEncoder().encodeToString(digest.digest())
        return@withContext FileInfo(total, checksum)
    }

    private fun replaceWith(source: Path, target: Path) {
        try {
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING)
        }
    }

    fun formFullFilePath(baseDir: String, caseId: String, fileKey: String): String {
        val encoded = URLEncoder.encode(fileKey, "UTF-8")
        return "$baseDir/$caseId/$encoded"
    }

    fun formLocalUrls(caseId: String, fileUid: UUID, baseUrl: String? = null): String {
        return "${baseUrl ?: "http://$localHost:$localPort"}/v1/cases/$caseId/files/$fileUid"
    }

    suspend fun deleteFile(caseId: String, fileKey: String): Boolean = withContext(Dispatchers.IO) {
        val baseDir = createAndGetLocalDirectory()
        val targetFile = File(formFullFilePath(baseDir, caseId, fileKey))
        try {
            if (!targetFile.exists()) {
                log.info("File to delete not found: case=$caseId key='$fileKey' path=${targetFile.absolutePath}")
                return@withContext false
            }
            val deleted = targetFile.delete()
            if (deleted) {
                // prune empty directories up to the case folder, and delete empty case folder if applicable
                val caseDir = File(baseDir, caseId).absoluteFile
                var parent = targetFile.parentFile
                while (parent != null && parent.absoluteFile != caseDir && (parent.list()?.isEmpty() == true)) {
                    if (!parent.delete()) break
                    parent = parent.parentFile
                }
                if (caseDir.exists() && caseDir.isDirectory && (caseDir.list()?.isEmpty() == true)) {
                    caseDir.delete()
                }
            }
            return@withContext deleted
        } catch (e: Exception) {
            log.warn("Failed to delete local file case=$caseId key='$fileKey': ${e.message}")
            return@withContext false
        }
    }
}