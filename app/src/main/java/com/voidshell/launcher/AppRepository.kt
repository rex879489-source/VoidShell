package com.voidshell.launcher

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

class AppRepository(private val context: Context) {

    private val rootDir = File(context.filesDir, "webapps").apply { mkdirs() }
    private val indexFile = File(context.filesDir, "apps_registry.json")

    fun getAppDir(appId: String): File = File(rootDir, appId).apply { mkdirs() }
    fun getHtmlFile(appId: String): File = File(getAppDir(appId), "index.html")
    fun getIconFile(appId: String): File = File(getAppDir(appId), "icon.png")

    fun loadAll(): MutableList<WebMiniApp> {
        if (!indexFile.exists()) return mutableListOf()
        return try {
            val arr = JSONArray(indexFile.readText())
            val list = mutableListOf<WebMiniApp>()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val pObj = o.optJSONObject("permissions") ?: JSONObject()
                list.add(
                    WebMiniApp(
                        id = o.getString("id"),
                        name = o.getString("name"),
                        sourceType = AppSourceType.from(o.optString("sourceType")),
                        sourceUrl = o.optString("sourceUrl", ""),
                        customIcon = o.optBoolean("customIcon", false),
                        createdAt = o.optLong("createdAt", System.currentTimeMillis()),
                        permissions = AppPermissions(
                            camera = PermMode.from(pObj.optString("camera")),
                            microphone = PermMode.from(pObj.optString("microphone")),
                            location = PermMode.from(pObj.optString("location")),
                            files = pObj.optBoolean("files", true)
                        )
                    )
                )
            }
            list.sortedByDescending { it.createdAt }.toMutableList()
        } catch (_: Exception) {
            mutableListOf()
        }
    }

    fun saveAll(apps: List<WebMiniApp>) {
        val arr = JSONArray()
        apps.forEach { app ->
            val pObj = JSONObject().apply {
                put("camera", app.permissions.camera.value)
                put("microphone", app.permissions.microphone.value)
                put("location", app.permissions.location.value)
                put("files", app.permissions.files)
            }
            val o = JSONObject().apply {
                put("id", app.id)
                put("name", app.name)
                put("sourceType", app.sourceType.value)
                put("sourceUrl", app.sourceUrl)
                put("customIcon", app.customIcon)
                put("createdAt", app.createdAt)
                put("permissions", pObj)
            }
            arr.put(o)
        }
        indexFile.writeText(arr.toString())
    }

    fun newAppId(): String = "app-${UUID.randomUUID().toString().take(8)}"

    fun importLocalHtml(appId: String, uri: Uri) {
        val out = getHtmlFile(appId)
        context.contentResolver.openInputStream(uri)?.use { input ->
            out.outputStream().use { input.copyTo(it) }
        } ?: throw IllegalStateException("Cannot read selected file")
    }

    fun applyCustomIcon(appId: String, uri: Uri): Boolean {
        return try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                val bmp = BitmapFactory.decodeStream(input) ?: return false
                IconGenerator.saveScaledBitmap(bmp, getIconFile(appId))
                bmp.recycle()
                true
            } ?: false
        } catch (_: Exception) {
            false
        }
    }

    fun ensureIcon(app: WebMiniApp) {
        val f = getIconFile(app.id)
        if (!f.exists()) {
            IconGenerator.generateDefaultIcon(app.name, f)
        }
    }

    suspend fun downloadGithubHtml(appId: String, inputUrl: String): String = withContext(Dispatchers.IO) {
        val candidates = normalizeGithubCandidates(inputUrl.trim())
        var lastErr: Exception? = null
        for (urlStr in candidates) {
            try {
                val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 12000
                    readTimeout = 15000
                    instanceFollowRedirects = true
                    setRequestProperty("User-Agent", "VoidShell-Android/1.0")
                }
                val code = conn.responseCode
                if (code in 200..299) {
                    val bytes = conn.inputStream.use { it.readBytes() }
                    val text = String(bytes, Charsets.UTF_8)
                    if (!text.contains("<html", ignoreCase = true) && !text.contains("<!doctype", ignoreCase = true)) {
                        throw IllegalArgumentException("Fetched file does not appear to be valid HTML")
                    }
                    getHtmlFile(appId).writeBytes(bytes)
                    return@withContext urlStr
                } else {
                    lastErr = IllegalStateException("HTTP $code from $urlStr")
                }
            } catch (e: Exception) {
                lastErr = e
            }
        }
        throw lastErr ?: IllegalStateException("Failed to fetch HTML from GitHub")
    }

    private fun normalizeGithubCandidates(url: String): List<String> {
        val clean = url.removeSuffix("/")
        // Convert github.com/user/repo/blob/branch/file.html -> raw.githubusercontent.com
        val blobRegex = Regex("^https?://github\\.com/([^/]+)/([^/]+)/blob/(.+)$")
        blobRegex.find(clean)?.let { m ->
            val (user, repo, rest) = m.destructured
            return listOf("https://raw.githubusercontent.com/$user/$repo/$rest")
        }
        // Convert github.com/user/repo -> try main/index.html then master/index.html
        val repoRegex = Regex("^https?://github\\.com/([^/]+)/([^/]+)$")
        repoRegex.find(clean)?.let { m ->
            val (user, repo) = m.destructured
            return listOf(
                "https://raw.githubusercontent.com/$user/$repo/main/index.html",
                "https://raw.githubusercontent.com/$user/$repo/master/index.html"
            )
        }
        // GitHub Pages root or direct URL
        return if (!clean.endsWith(".html", ignoreCase = true) && !clean.endsWith(".htm", ignoreCase = true)) {
            listOf("$clean/index.html", url)
        } else {
            listOf(url)
        }
    }

    fun getBundleSizeBytes(appId: String): Long {
        val dir = File(rootDir, appId)
        if (!dir.exists()) return 0L
        return dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    fun deleteApp(appId: String) {
        File(rootDir, appId).deleteRecursively()
    }
}
