package com.empresa.vaultdrive.data.repository

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import com.empresa.vaultdrive.data.api.OneDriveApi
import com.empresa.vaultdrive.data.model.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

private const val TAG = "VaultDrive"

class Repository(private val context: Context) {

    private val api = OneDriveApi.create()
    private val uploadClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(120, TimeUnit.SECONDS)
        .build()

    private fun bearer(t: String) = "Bearer $t"

    // ── Archivos propios ──────────────────────────────────────────

    suspend fun getChildren(token: String, folderId: String, driveId: String? = null): Result<List<FileItem>> =
        withContext(Dispatchers.IO) {
            try {
                val resp = if (!driveId.isNullOrBlank())
                    api.getChildrenByDrive(bearer(token), driveId, folderId)
                else
                    api.getChildren(bearer(token), folderId)
                if (resp.isSuccessful) {
                    val items = resp.body()?.value?.map { it.toFileItem() }
                        ?.sortedWith(compareBy({ !it.isFolder }, { it.name.lowercase() }))
                        ?: emptyList()
                    Result.Success(items)
                } else Result.Error("Error ${resp.code()}: ${resp.message()}")
            } catch (e: Exception) {
                Log.e(TAG, "getChildren: ${e.message}")
                Result.Error(e.message ?: "Error de red")
            }
        }

    // ── sharedWithMe ──────────────────────────────────────────────

    suspend fun getSharedWithMe(token: String): Result<List<FileItem>> =
        withContext(Dispatchers.IO) {
            try {
                val resp = api.getSharedWithMe(bearer(token))
                if (resp.isSuccessful) {
                    val items = resp.body()?.value?.map { it.toFileItem() }
                        ?.filter { it.name.isNotBlank() } ?: emptyList()
                    Log.d(TAG, "sharedWithMe: ${items.size} items")
                    Result.Success(items)
                } else {
                    Log.e(TAG, "sharedWithMe error ${resp.code()}")
                    Result.Success(emptyList())
                }
            } catch (e: Exception) {
                Log.e(TAG, "sharedWithMe: ${e.message}")
                Result.Success(emptyList())
            }
        }

    // ── SharePoint Sites ──────────────────────────────────────────
    // Devuelve una SharedFolder por cada drive de cada site
    // con un ID único = "site_{siteId}_{driveId}" para evitar colisiones

    suspend fun getSharedFoldersFromSites(token: String): Result<List<FileItem>> =
        withContext(Dispatchers.IO) {
            val result = mutableListOf<FileItem>()
            try {
                val sites = mutableListOf<SiteItem>()

                val followedResp = api.getFollowedSites(bearer(token))
                if (followedResp.isSuccessful) {
                    sites.addAll(followedResp.body()?.value ?: emptyList())
                    Log.d(TAG, "followedSites: ${sites.size}")
                } else {
                    Log.e(TAG, "followedSites error ${followedResp.code()}")
                }

                // Siempre complementar con la búsqueda general del tenant,
                // por si followedSites no incluye todos los sites relevantes
                val allResp = api.getSites(bearer(token))
                if (allResp.isSuccessful) {
                    val allSites = allResp.body()?.value ?: emptyList()
                    val existingIds = sites.map { it.id }.toSet()
                    sites.addAll(allSites.filter { it.id !in existingIds })
                    Log.d(TAG, "sites?search=* añadidos: ${allSites.count { it.id !in existingIds }}")
                } else {
                    Log.e(TAG, "getSites error ${allResp.code()}: ${allResp.errorBody()?.string()}")
                }

                for (site in sites) {
                    // Nombre del site con fallback final para evitar carpetas sin nombre
                    val siteName = site.displayName.ifBlank { site.name.ifBlank { "Carpeta compartida" } }
                    try {
                        val drivesResp = api.getSiteDrives(bearer(token), site.id)
                        if (!drivesResp.isSuccessful) continue
                        val drives = drivesResp.body()?.value ?: continue
                        Log.d(TAG, "Site '$siteName': ${drives.size} drives")

                        for (drive in drives) {
                            val driveName = drive.name.ifBlank { "Documentos" }
                            val folderName = when (driveName.lowercase()) {
                                "documents", "documentos" -> siteName
                                else -> "$siteName — $driveName"
                            }
                            val uniqueId = "site_${site.id}_${drive.id}"
                            result.add(FileItem(
                                id       = uniqueId,
                                name     = folderName,
                                isFolder = true,
                                isShared = true,
                                driveId  = drive.id
                            ))
                            Log.d(TAG, "  + '$folderName' driveId=${drive.id}")
                        }
                    } catch (e: Exception) {
                        Log.e(TAG, "Error site ${site.id}: ${e.message}")
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "getSharedFoldersFromSites: ${e.message}")
            }
            Result.Success(result)
        }

    // ── Crear carpeta ─────────────────────────────────────────────

    suspend fun createFolder(token: String, parentId: String, name: String, driveId: String? = null): Result<FileItem> =
        withContext(Dispatchers.IO) {
            try {
                val realId = if (parentId.startsWith("site_")) "root" else parentId
                val isRoot = realId == "root"
                val hasExtDrive = !driveId.isNullOrBlank()
                val resp = when {
                    isRoot && hasExtDrive ->
                        api.createFolderInDriveRoot(bearer(token), driveId!!, CreateFolderRequest(name.trim()))
                    hasExtDrive ->
                        api.createFolderInDrive(bearer(token), driveId!!, realId, CreateFolderRequest(name.trim()))
                    else ->
                        api.createFolder(bearer(token), realId, CreateFolderRequest(name.trim()))
                }
                if (resp.isSuccessful) Result.Success(resp.body()!!.toFileItem())
                else Result.Error("Error ${resp.code()}: ${resp.message()}")
            } catch (e: Exception) { Result.Error(e.message ?: "Error") }
        }

    // ── Renombrar ──────────────────────────────────────────────────

    suspend fun renameItem(token: String, itemId: String, newName: String, driveId: String? = null): Result<FileItem> =
        withContext(Dispatchers.IO) {
            try {
                val resp = if (!driveId.isNullOrBlank())
                    api.renameItemByDrive(bearer(token), driveId, itemId, RenameRequest(newName.trim()))
                else
                    api.renameItem(bearer(token), itemId, RenameRequest(newName.trim()))
                if (resp.isSuccessful) Result.Success(resp.body()!!.toFileItem())
                else Result.Error("Error ${resp.code()}: ${resp.message()}")
            } catch (e: Exception) {
                Result.Error(e.message ?: "Error al renombrar")
            }
        }

    // ── Subir archivo ─────────────────────────────────────────────

    suspend fun uploadFile(
        token: String, parentId: String, uri: Uri,
        customName: String? = null, driveId: String? = null, onProgress: (Int) -> Unit = {}
    ): Result<FileItem> = withContext(Dispatchers.IO) {
        var tmp: File? = null
        try {
            val finalName = customName?.ifBlank { null } ?: getFileName(uri)
            tmp = File(context.cacheDir, "up_${System.currentTimeMillis()}")
            context.contentResolver.openInputStream(uri)?.use { i ->
                FileOutputStream(tmp).use { o -> i.copyTo(o) }
            } ?: return@withContext Result.Error("No se puede abrir el archivo")

            // Si el parentId es sintético de site, usar "root" en el drive correspondiente
            val realParentId = if (parentId.startsWith("site_")) "root" else parentId
            val isRoot = realParentId == "root"
            val hasExternalDrive = !driveId.isNullOrBlank()

            if (tmp.length() <= 4 * 1024 * 1024) {
                onProgress(10)
                val body = tmp.asRequestBody(getMime(finalName).toMediaType())
                val resp = when {
                    isRoot && hasExternalDrive ->
                        api.uploadSmallToRootByDrive(bearer(token), driveId!!, finalName, body)
                    isRoot ->
                        api.uploadSmallToRoot(bearer(token), finalName, body)
                    hasExternalDrive ->
                        api.uploadSmallByDrive(bearer(token), driveId!!, realParentId, finalName, body)
                    else ->
                        api.uploadSmall(bearer(token), realParentId, finalName, body)
                }
                onProgress(100)
                if (resp.isSuccessful) Result.Success(resp.body()!!.toFileItem())
                else {
                    val err = resp.errorBody()?.string() ?: ""
                    android.util.Log.e("VaultDrive", "uploadSmall error ${resp.code()}: $err")
                    Result.Error("Error ${resp.code()}: ${resp.message()}")
                }
            } else uploadLarge(token, realParentId, finalName, tmp, driveId, isRoot, onProgress)
        } catch (e: Exception) {
            android.util.Log.e("VaultDrive", "uploadFile exc: ${e.message}", e)
            Result.Error(e.message ?: "Error al subir")
        } finally { tmp?.delete() }
    }

    private suspend fun uploadLarge(
        token: String, parentId: String, name: String,
        file: File, driveId: String?, isRoot: Boolean, onProgress: (Int) -> Unit
    ): Result<FileItem> {
        val hasExternalDrive = !driveId.isNullOrBlank()
        val sessionResp = when {
            isRoot && hasExternalDrive ->
                api.createUploadSessionToRootByDrive(bearer(token), driveId!!, name, UploadSessionRequest())
            isRoot ->
                api.createUploadSessionToRoot(bearer(token), name, UploadSessionRequest())
            hasExternalDrive ->
                api.createUploadSessionByDrive(bearer(token), driveId!!, parentId, name, UploadSessionRequest())
            else ->
                api.createUploadSession(bearer(token), parentId, name, UploadSessionRequest())
        }

        if (!sessionResp.isSuccessful) return Result.Error("No se pudo iniciar la subida (${sessionResp.code()})")
        val uploadUrl = sessionResp.body()!!.uploadUrl
        val fileSize = file.length()
        val chunkSize = 5 * 1024 * 1024
        var offset = 0L
        file.inputStream().use { stream ->
            while (offset < fileSize) {
                val len = minOf(chunkSize.toLong(), fileSize - offset).toInt()
                val chunk = ByteArray(len).also { stream.read(it) }
                val req = Request.Builder().url(uploadUrl)
                    .put(chunk.toRequestBody("application/octet-stream".toMediaType()))
                    .header("Content-Range", "bytes $offset-${offset + len - 1}/$fileSize").build()
                val resp = uploadClient.newCall(req).execute()
                if (!resp.isSuccessful && resp.code != 202)
                    return Result.Error("Error en fragmento: ${resp.code}")
                offset += len
                onProgress(((offset.toFloat() / fileSize) * 100).toInt())
            }
        }
        return Result.Success(FileItem(id = "", name = name, isFolder = false, size = fileSize))
    }

    private fun getFileName(uri: Uri): String {
        var name = "file_${System.currentTimeMillis()}"
        context.contentResolver.query(uri, null, null, null, null)?.use { c ->
            val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (c.moveToFirst() && idx >= 0) name = c.getString(idx) ?: name
        }
        return name.replace(Regex("[/\\\\:*?\"<>|]"), "_")
    }

    private fun getMime(name: String) = when (name.substringAfterLast('.', "").lowercase()) {
        "jpg", "jpeg" -> "image/jpeg"
        "png" -> "image/png"
        "gif" -> "image/gif"
        "mp4" -> "video/mp4"
        "pdf" -> "application/pdf"
        else -> "application/octet-stream"
    }
}
