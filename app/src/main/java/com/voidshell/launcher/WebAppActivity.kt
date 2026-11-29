package com.voidshell.launcher

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.util.Base64
import android.view.View
import android.view.WindowManager
import android.webkit.*
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.webkit.WebViewAssetLoader
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.voidshell.launcher.databinding.ActivityWebappBinding
import java.io.File
import java.io.FileOutputStream

class WebAppActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_APP_ID = "extra_app_id"
    }

    private lateinit var binding: ActivityWebappBinding
    private lateinit var repo: AppRepository
    private lateinit var app: WebMiniApp

    private var pendingWebPermRequest: PermissionRequest? = null
    private var pendingGeoOrigin: String? = null
    private var pendingGeoCallback: GeolocationPermissions.Callback? = null
    private var fileUploadCallback: ValueCallback<Array<Uri>>? = null
    private var lastBackPress = 0L

    private val osPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { _ ->
        pendingWebPermRequest?.let { req ->
            resolvePermissionRequest(req)
            pendingWebPermRequest = null
        }
        pendingGeoOrigin?.let { origin ->
            val granted = hasOsPerm(Manifest.permission.ACCESS_FINE_LOCATION) ||
                hasOsPerm(Manifest.permission.ACCESS_COARSE_LOCATION)
            pendingGeoCallback?.invoke(origin, granted, false)
            pendingGeoOrigin = null
            pendingGeoCallback = null
        }
    }

    private val fileChooserLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val cb = fileUploadCallback
        fileUploadCallback = null
        if (cb == null) return@registerForActivityResult
        if (result.resultCode != Activity.RESULT_OK || result.data == null) {
            cb.onReceiveValue(null)
            return@registerForActivityResult
        }
        val data = result.data!!
        val uris = mutableListOf<Uri>()
        data.clipData?.let { clip ->
            for (i in 0 until clip.itemCount) uris.add(clip.getItemAt(i).uri)
        } ?: data.data?.let { uris.add(it) }
        cb.onReceiveValue(if (uris.isEmpty()) null else uris.toTypedArray())
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityWebappBinding.inflate(layoutInflater)
        setContentView(binding.root)

        enterImmersiveFullscreen()

        repo = AppRepository(this)
        val appId = intent.getStringExtra(EXTRA_APP_ID) ?: run { finish(); return }
        app = repo.loadAll().firstOrNull { it.id == appId } ?: run { finish(); return }

        setupWebView()
        setupBackNavigation()
        loadTargetApp()
    }

    private fun enterImmersiveFullscreen() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) enterImmersiveFullscreen()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        val wv = binding.webView
        wv.setBackgroundColor(android.graphics.Color.BLACK)
        wv.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            allowFileAccess = false
            allowContentAccess = true
            mediaPlaybackRequiresUserGesture = false
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            useWideViewPort = true
            loadWithOverviewMode = true
            setSupportZoom(true)
            builtInZoomControls = true
            displayZoomControls = false
        }

        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(wv, true)

        val appDir = repo.getAppDir(app.id)
        val assetLoader = WebViewAssetLoader.Builder()
            .setDomain("${app.id}.webapp.local")
            .addPathHandler("/", WebViewAssetLoader.InternalStoragePathHandler(this, appDir))
            .build()

        wv.addJavascriptInterface(NativeBridge(), "VoidShellBridge")

        wv.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(
                view: WebView,
                request: WebResourceRequest
            ): WebResourceResponse? {
                return if (app.sourceType != AppSourceType.LIVE_URL) {
                    assetLoader.shouldInterceptRequest(request.url)
                } else {
                    null
                }
            }

            override fun onPageFinished(view: WebView, url: String?) {
                super.onPageFinished(view, url)
                binding.loadingBar.visibility = View.GONE
                // Polyfill navigator.share so web apps open the native Android share sheet
                view.evaluateJavascript(
                    """
                    (function(){
                      if(!navigator.share && window.VoidShellBridge){
                        navigator.share = function(data){
                          return new Promise(function(resolve){
                            window.VoidShellBridge.shareText(
                              data.title || '', data.text || '', data.url || ''
                            );
                            resolve();
                          });
                        };
                      }
                    })();
                    """.trimIndent(), null
                )
            }
        }

        wv.webChromeClient = object : WebChromeClient() {
            override fun onPermissionRequest(request: PermissionRequest) {
                runOnUiThread { handleWebPermission(request) }
            }

            override fun onGeolocationPermissionsShowPrompt(
                origin: String,
                callback: GeolocationPermissions.Callback
            ) {
                runOnUiThread { handleGeoPermission(origin, callback) }
            }

            override fun onShowFileChooser(
                webView: WebView,
                filePathCallback: ValueCallback<Array<Uri>>,
                fileChooserParams: FileChooserParams
            ): Boolean {
                if (!app.permissions.files) {
                    Toast.makeText(this@WebAppActivity, "File access denied for ${app.name}", Toast.LENGTH_SHORT).show()
                    filePathCallback.onReceiveValue(null)
                    return true
                }
                fileUploadCallback?.onReceiveValue(null)
                fileUploadCallback = filePathCallback

                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    val types = fileChooserParams.acceptTypes.filter { it.isNotBlank() }
                    type = if (types.size == 1 && types[0].contains("/")) types[0] else "*/*"
                    if (types.size > 1) putExtra(Intent.EXTRA_MIME_TYPES, types.toTypedArray())
                    if (fileChooserParams.mode == FileChooserParams.MODE_OPEN_MULTIPLE) {
                        putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                    }
                }
                fileChooserLauncher.launch(Intent.createChooser(intent, "Select file"))
                return true
            }
        }

        wv.setDownloadListener { url, _, contentDisposition, mimeType, _ ->
            if (!app.permissions.files) {
                Toast.makeText(this, "Downloads disabled for ${app.name}", Toast.LENGTH_SHORT).show()
                return@setDownloadListener
            }
            val filename = URLUtil.guessFileName(url, contentDisposition, mimeType)
            if (url.startsWith("blob:") || url.startsWith("data:")) {
                val safeName = filename.replace("'", "")
                val safeMime = (mimeType ?: "application/octet-stream").replace("'", "")
                wv.evaluateJavascript(
                    """
                    (function(){
                      fetch('$url').then(r=>r.blob()).then(b=>{
                        var rd=new FileReader();
                        rd.onloadend=function(){
                          var b64=rd.result.split(',')[1]||'';
                          window.VoidShellBridge.saveBase64Download(b64,'$safeName','$safeMime');
                        };
                        rd.readAsDataURL(b);
                      });
                    })();
                    """.trimIndent(), null
                )
            } else {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
            }
        }
    }

    private fun handleWebPermission(request: PermissionRequest) {
        val resources = request.resources
        val needsCam = resources.contains(PermissionRequest.RESOURCE_VIDEO_CAPTURE)
        val needsMic = resources.contains(PermissionRequest.RESOURCE_AUDIO_CAPTURE)

        val camMode = app.permissions.camera
        val micMode = app.permissions.microphone

        if ((needsCam && camMode == PermMode.DENY) || (needsMic && micMode == PermMode.DENY)) {
            request.deny()
            return
        }

        val mustAsk = (needsCam && camMode == PermMode.ASK) || (needsMic && micMode == PermMode.ASK)
        if (mustAsk) {
            val labels = buildList {
                if (needsCam) add("Camera")
                if (needsMic) add("Microphone")
            }.joinToString(" & ")

            MaterialAlertDialogBuilder(this)
                .setTitle("Permission Request")
                .setMessage("${app.name} is requesting access to: $labels")
                .setCancelable(false)
                .setPositiveButton("Allow Always") { _, _ ->
                    if (needsCam) app.permissions.camera = PermMode.ALLOW
                    if (needsMic) app.permissions.microphone = PermMode.ALLOW
                    saveAppPermissions()
                    resolvePermissionRequest(request)
                }
                .setNeutralButton("Allow Once") { _, _ ->
                    resolvePermissionRequest(request)
                }
                .setNegativeButton("Deny") { _, _ ->
                    if (needsCam) app.permissions.camera = PermMode.DENY
                    if (needsMic) app.permissions.microphone = PermMode.DENY
                    saveAppPermissions()
                    request.deny()
                }
                .show()
        } else {
            resolvePermissionRequest(request)
        }
    }

    private fun resolvePermissionRequest(request: PermissionRequest) {
        val missingOs = mutableListOf<String>()
        val resources = request.resources
        if (resources.contains(PermissionRequest.RESOURCE_VIDEO_CAPTURE) && !hasOsPerm(Manifest.permission.CAMERA)) {
            missingOs.add(Manifest.permission.CAMERA)
        }
        if (resources.contains(PermissionRequest.RESOURCE_AUDIO_CAPTURE) && !hasOsPerm(Manifest.permission.RECORD_AUDIO)) {
            missingOs.add(Manifest.permission.RECORD_AUDIO)
        }

        if (missingOs.isNotEmpty()) {
            pendingWebPermRequest = request
            osPermLauncher.launch(missingOs.toTypedArray())
            return
        }

        val grantable = resources.filter {
            (it == PermissionRequest.RESOURCE_VIDEO_CAPTURE && hasOsPerm(Manifest.permission.CAMERA)) ||
                (it == PermissionRequest.RESOURCE_AUDIO_CAPTURE && hasOsPerm(Manifest.permission.RECORD_AUDIO))
        }.toTypedArray()

        if (grantable.isNotEmpty()) request.grant(grantable) else request.deny()
    }

    private fun handleGeoPermission(origin: String, callback: GeolocationPermissions.Callback) {
        when (app.permissions.location) {
            PermMode.DENY -> callback.invoke(origin, false, false)
            PermMode.ALLOW -> ensureOsLocation(origin, callback)
            PermMode.ASK -> {
                MaterialAlertDialogBuilder(this)
                    .setTitle("Location Request")
                    .setMessage("${app.name} wants to access your device location.")
                    .setCancelable(false)
                    .setPositiveButton("Allow Always") { _, _ ->
                        app.permissions.location = PermMode.ALLOW
                        saveAppPermissions()
                        ensureOsLocation(origin, callback)
                    }
                    .setNegativeButton("Deny") { _, _ ->
                        app.permissions.location = PermMode.DENY
                        saveAppPermissions()
                        callback.invoke(origin, false, false)
                    }
                    .show()
            }
        }
    }

    private fun ensureOsLocation(origin: String, callback: GeolocationPermissions.Callback) {
        if (hasOsPerm(Manifest.permission.ACCESS_FINE_LOCATION) || hasOsPerm(Manifest.permission.ACCESS_COARSE_LOCATION)) {
            callback.invoke(origin, true, false)
        } else {
            pendingGeoOrigin = origin
            pendingGeoCallback = callback
            osPermLauncher.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
        }
    }

    private fun saveAppPermissions() {
        val list = repo.loadAll()
        val idx = list.indexOfFirst { it.id == app.id }
        if (idx >= 0) {
            list[idx] = app
            repo.saveAll(list)
        }
    }

    private fun hasOsPerm(perm: String): Boolean =
        ContextCompat.checkSelfPermission(this, perm) == PackageManager.PERMISSION_GRANTED

    private fun loadTargetApp() {
        if (app.sourceType == AppSourceType.LIVE_URL) {
            binding.webView.loadUrl(app.sourceUrl)
        } else {
            binding.webView.loadUrl("https://${app.id}.webapp.local/index.html")
        }
    }

    private fun setupBackNavigation() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (binding.webView.canGoBack()) {
                    binding.webView.goBack()
                    return
                }
                val now = System.currentTimeMillis()
                if (now - lastBackPress < 1800) {
                    finish()
                } else {
                    lastBackPress = now
                    Toast.makeText(this@WebAppActivity, "Press back again to exit ${app.name}", Toast.LENGTH_SHORT).show()
                }
            }
        })
    }

    override fun onDestroy() {
        binding.webView.destroy()
        super.onDestroy()
    }

    inner class NativeBridge {
        @JavascriptInterface
        fun shareText(title: String, text: String, url: String) {
            val body = listOf(text, url).filter { it.isNotBlank() }.joinToString("\n")
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                if (title.isNotBlank()) putExtra(Intent.EXTRA_SUBJECT, title)
                putExtra(Intent.EXTRA_TEXT, body)
            }
            startActivity(Intent.createChooser(intent, "Share"))
        }

        @JavascriptInterface
        fun saveBase64Download(base64Data: String, fileName: String, mimeType: String) {
            try {
                val bytes = Base64.decode(base64Data, Base64.DEFAULT)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val cv = ContentValues().apply {
                        put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                        put(MediaStore.Downloads.MIME_TYPE, mimeType)
                        put(MediaStore.Downloads.IS_PENDING, 1)
                    }
                    val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv)
                        ?: throw IllegalStateException("MediaStore failed")
                    contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
                    cv.clear()
                    cv.put(MediaStore.Downloads.IS_PENDING, 0)
                    contentResolver.update(uri, cv, null, null)
                } else {
                    @Suppress("DEPRECATION")
                    val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                    dir.mkdirs()
                    FileOutputStream(File(dir, fileName)).use { it.write(bytes) }
                }
                runOnUiThread {
                    Toast.makeText(this@WebAppActivity, "Saved $fileName to Downloads", Toast.LENGTH_SHORT).show()
                }
            } catch (e: Exception) {
                runOnUiThread {
                    Toast.makeText(this@WebAppActivity, "Save failed: ${e.message}", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
}
