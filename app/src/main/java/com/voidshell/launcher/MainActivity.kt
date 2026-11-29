package com.voidshell.launcher

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.webkit.WebStorage
import android.webkit.WebView
import android.widget.ArrayAdapter
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.voidshell.launcher.databinding.*
import kotlinx.coroutines.launch
import java.text.DecimalFormat

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var repo: AppRepository
    private val apps = mutableListOf<WebMiniApp>()
    private val originSizes = mutableMapOf<String, Long>()

    private var currentTab = 0 // 0 = Apps, 1 = Permissions, 2 = Storage
    private var pendingHtmlUri: Uri? = null
    private var pendingIconUri: Uri? = null
    private var activeAddDialog: DialogAddAppBinding? = null
    private var activeEditDialog: DialogEditAppBinding? = null
    private var editingAppId: String? = null

    private val masterPerms = arrayOf(
        Manifest.permission.CAMERA,
        Manifest.permission.RECORD_AUDIO,
        Manifest.permission.ACCESS_FINE_LOCATION,
        Manifest.permission.ACCESS_COARSE_LOCATION
    )

    private val masterPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        updateMasterPermissionsUI()
    }

    private val pickHtmlLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            pendingHtmlUri = uri
            activeAddDialog?.txtSelectedFile?.text = uri.lastPathSegment ?: "Selected HTML file"
        }
    }

    private val pickIconLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            pendingIconUri = uri
            activeAddDialog?.txtSelectedIcon?.text = "Custom icon selected"
            activeEditDialog?.txtEditIconStatus?.text = "New icon selected"
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        repo = AppRepository(this)
        // Initialize Chromium WebStorage engine once so origin sizes can be queried
        WebView(this).destroy()

        binding.recyclerApps.layoutManager = GridLayoutManager(this, 3)
        binding.recyclerPermissions.layoutManager = LinearLayoutManager(this)
        binding.recyclerStorage.layoutManager = LinearLayoutManager(this)

        binding.btnAddApp.setOnClickListener { showAddAppDialog() }
        binding.btnGrantMasterPerms.setOnClickListener { masterPermLauncher.launch(masterPerms) }

        binding.bottomNav.setOnItemSelectedListener { item ->
            when (item.itemId) {
                R.id.nav_apps -> switchTab(0)
                R.id.nav_perms -> switchTab(1)
                R.id.nav_storage -> switchTab(2)
            }
            true
        }

        reloadData()
    }

    override fun onResume() {
        super.onResume()
        reloadData()
        updateMasterPermissionsUI()
    }

    private fun switchTab(tab: Int) {
        currentTab = tab
        binding.panelApps.visibility = if (tab == 0) View.VISIBLE else View.GONE
        binding.panelPermissions.visibility = if (tab == 1) View.VISIBLE else View.GONE
        binding.panelStorage.visibility = if (tab == 2) View.VISIBLE else View.GONE
        if (tab == 2) refreshWebStorageSizes()
    }

    private fun reloadData() {
        apps.clear()
        apps.addAll(repo.loadAll())
        apps.forEach { repo.ensureIcon(it) }

        binding.emptyAppsView.visibility = if (apps.isEmpty()) View.VISIBLE else View.GONE
        binding.recyclerApps.adapter = AppsGridAdapter()
        binding.recyclerPermissions.adapter = PermissionsAdapter()
        refreshWebStorageSizes()
        updateMasterPermissionsUI()
    }

    private fun updateMasterPermissionsUI() {
        val cam = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        val mic = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val loc = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

        binding.txtMasterStatus.text = buildString {
            append("Camera: ${if (cam) "Granted" else "Off"}  •  ")
            append("Mic: ${if (mic) "Granted" else "Off"}  •  ")
            append("Location: ${if (loc) "Granted" else "Off"}")
        }
        binding.btnGrantMasterPerms.visibility = if (cam && mic && loc) View.GONE else View.VISIBLE
    }

    private fun refreshWebStorageSizes() {
        WebStorage.getInstance().getOrigins { map ->
            originSizes.clear()
            map?.forEach { (k, v) ->
                val originStr = k as? String ?: return@forEach
                val originObj = v as? WebStorage.Origin ?: return@forEach
                originSizes[originStr.removeSuffix("/")] = originObj.usage
            }
            runOnUiThread {
                var totalBytes = 0L
                apps.forEach { app ->
                    totalBytes += repo.getBundleSizeBytes(app.id) + (originSizes[app.getOrigin()] ?: 0L)
                }
                binding.txtTotalStorage.text = "Total App & Data Footprint: ${formatBytes(totalBytes)}"
                binding.recyclerStorage.adapter = StorageAdapter()
            }
        }
    }

    private fun showAddAppDialog() {
        pendingHtmlUri = null
        pendingIconUri = null
        val dlgBinding = DialogAddAppBinding.inflate(layoutInflater)
        activeAddDialog = dlgBinding

        dlgBinding.rgSource.setOnCheckedChangeListener { _, checkedId ->
            val isLocal = checkedId == R.id.rbLocal
            dlgBinding.groupLocalPicker.visibility = if (isLocal) View.VISIBLE else View.GONE
            dlgBinding.groupGithubInput.visibility = if (isLocal) View.GONE else View.VISIBLE
        }

        dlgBinding.btnPickHtml.setOnClickListener {
            pickHtmlLauncher.launch(arrayOf("text/html", "application/xhtml+xml", "*/*"))
        }
        dlgBinding.btnPickIcon.setOnClickListener {
            pickIconLauncher.launch(arrayOf("image/*"))
        }

        val dialog = MaterialAlertDialogBuilder(this)
            .setView(dlgBinding.root)
            .setCancelable(true)
            .create()

        dlgBinding.btnCancelAdd.setOnClickListener { dialog.dismiss() }
        dlgBinding.btnConfirmAdd.setOnClickListener {
            val name = dlgBinding.edtAppName.text.toString().trim()
            if (name.isEmpty()) {
                Toast.makeText(this, "Enter an app name", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            val isLocal = dlgBinding.rgSource.checkedRadioButtonId == R.id.rbLocal
            val appId = repo.newAppId()

            if (isLocal) {
                val uri = pendingHtmlUri
                if (uri == null) {
                    Toast.makeText(this, "Select an HTML file", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                try {
                    repo.importLocalHtml(appId, uri)
                    val hasCustomIcon = pendingIconUri?.let { repo.applyCustomIcon(appId, it) } ?: false
                    val newApp = WebMiniApp(appId, name, AppSourceType.LOCAL_HTML, "", hasCustomIcon)
                    repo.ensureIcon(newApp)
                    apps.add(0, newApp)
                    repo.saveAll(apps)
                    dialog.dismiss()
                    reloadData()
                } catch (e: Exception) {
                    repo.deleteApp(appId)
                    Toast.makeText(this, "Import error: ${e.message}", Toast.LENGTH_LONG).show()
                }
            } else {
                val url = dlgBinding.edtGithubUrl.text.toString().trim()
                if (!url.startsWith("http://") && !url.startsWith("https://")) {
                    Toast.makeText(this, "Enter a valid http/https URL", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                val liveMode = dlgBinding.chkLiveMode.isChecked
                if (liveMode) {
                    val hasCustomIcon = pendingIconUri?.let { repo.applyCustomIcon(appId, it) } ?: false
                    val newApp = WebMiniApp(appId, name, AppSourceType.LIVE_URL, url, hasCustomIcon)
                    repo.ensureIcon(newApp)
                    apps.add(0, newApp)
                    repo.saveAll(apps)
                    dialog.dismiss()
                    reloadData()
                } else {
                    dlgBinding.btnConfirmAdd.isEnabled = false
                    dlgBinding.btnConfirmAdd.text = "Fetching…"
                    lifecycleScope.launch {
                        try {
                            repo.downloadGithubHtml(appId, url)
                            val hasCustomIcon = pendingIconUri?.let { repo.applyCustomIcon(appId, it) } ?: false
                            val newApp = WebMiniApp(appId, name, AppSourceType.GITHUB_HTML, url, hasCustomIcon)
                            repo.ensureIcon(newApp)
                            apps.add(0, newApp)
                            repo.saveAll(apps)
                            dialog.dismiss()
                            reloadData()
                        } catch (e: Exception) {
                            repo.deleteApp(appId)
                            dlgBinding.btnConfirmAdd.isEnabled = true
                            dlgBinding.btnConfirmAdd.text = "Install App"
                            Toast.makeText(this@MainActivity, "Fetch failed: ${e.message}", Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }
        }

        dialog.setOnDismissListener { activeAddDialog = null }
        dialog.show()
    }

    private fun showEditAppDialog(app: WebMiniApp) {
        pendingIconUri = null
        editingAppId = app.id
        val dlgBinding = DialogEditAppBinding.inflate(layoutInflater)
        activeEditDialog = dlgBinding

        dlgBinding.edtEditName.setText(app.name)
        dlgBinding.btnUpdateFromGithub.visibility =
            if (app.sourceType == AppSourceType.GITHUB_HTML) View.VISIBLE else View.GONE

        dlgBinding.btnEditPickIcon.setOnClickListener {
            pickIconLauncher.launch(arrayOf("image/*"))
        }

        val dialog = MaterialAlertDialogBuilder(this)
            .setView(dlgBinding.root)
            .create()

        dlgBinding.btnUpdateFromGithub.setOnClickListener {
            dlgBinding.btnUpdateFromGithub.isEnabled = false
            dlgBinding.btnUpdateFromGithub.text = "Updating…"
            lifecycleScope.launch {
                try {
                    repo.downloadGithubHtml(app.id, app.sourceUrl)
                    Toast.makeText(this@MainActivity, "Updated from GitHub", Toast.LENGTH_SHORT).show()
                    dialog.dismiss()
                    reloadData()
                } catch (e: Exception) {
                    dlgBinding.btnUpdateFromGithub.isEnabled = true
                    dlgBinding.btnUpdateFromGithub.text = "Update HTML from GitHub"
                    Toast.makeText(this@MainActivity, "Update failed: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }

        dlgBinding.btnSaveEdit.setOnClickListener {
            val newName = dlgBinding.edtEditName.text.toString().trim()
            if (newName.isNotEmpty()) app.name = newName
            val changedIcon = pendingIconUri?.let { repo.applyCustomIcon(app.id, it) } ?: false
            if (changedIcon) {
                app.customIcon = true
            } else if (!app.customIcon) {
                IconGenerator.generateDefaultIcon(app.name, repo.getIconFile(app.id))
            }
            repo.saveAll(apps)
            dialog.dismiss()
            reloadData()
        }

        dlgBinding.btnDeleteApp.setOnClickListener {
            WebStorage.getInstance().deleteOrigin(app.getOrigin())
            repo.deleteApp(app.id)
            apps.removeAll { it.id == app.id }
            repo.saveAll(apps)
            dialog.dismiss()
            reloadData()
        }

        dialog.setOnDismissListener { activeEditDialog = null }
        dialog.show()
    }

    private fun launchApp(app: WebMiniApp) {
        startActivity(Intent(this, WebAppActivity::class.java).apply {
            putExtra(WebAppActivity.EXTRA_APP_ID, app.id)
        })
    }

    private fun formatBytes(bytes: Long): String {
        if (bytes <= 0) return "0 B"
        val units = arrayOf("B", "KB", "MB", "GB")
        val digitGroups = (Math.log10(bytes.toDouble()) / Math.log10(1024.0)).toInt()
        return "${DecimalFormat("#,##0.#").format(bytes / Math.pow(1024.0, digitGroups.toDouble()))} ${units[digitGroups]}"
    }

    // =========================================================
    // ADAPTERS
    // =========================================================
    inner class AppsGridAdapter : RecyclerView.Adapter<AppsGridAdapter.VH>() {
        inner class VH(val b: ItemAppCardBinding) : RecyclerView.ViewHolder(b.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            VH(ItemAppCardBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun getItemCount() = apps.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val app = apps[position]
            holder.b.txtAppTitle.text = app.name
            holder.b.txtAppType.text = when (app.sourceType) {
                AppSourceType.LOCAL_HTML -> "LOCAL"
                AppSourceType.GITHUB_HTML -> "GITHUB"
                AppSourceType.LIVE_URL -> "PWA"
            }
            val iconFile = repo.getIconFile(app.id)
            if (iconFile.exists()) {
                holder.b.imgAppIcon.setImageBitmap(BitmapFactory.decodeFile(iconFile.absolutePath))
            }
            holder.b.root.setOnClickListener { launchApp(app) }
            holder.b.root.setOnLongClickListener {
                showEditAppDialog(app)
                true
            }
        }
    }

    inner class PermissionsAdapter : RecyclerView.Adapter<PermissionsAdapter.VH>() {
        inner class VH(val b: ItemPermissionRowBinding) : RecyclerView.ViewHolder(b.root)
        private val modes = arrayOf("Ask", "Allow", "Deny")

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            VH(ItemPermissionRowBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun getItemCount() = apps.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val app = apps[position]
            val b = holder.b
            b.txtPermAppName.text = app.name
            val iconFile = repo.getIconFile(app.id)
            if (iconFile.exists()) b.imgPermIcon.setImageBitmap(BitmapFactory.decodeFile(iconFile.absolutePath))

            fun setupSpin(spinner: android.widget.Spinner, current: PermMode, onChange: (PermMode) -> Unit) {
                spinner.adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, modes)
                spinner.setSelection(current.ordinal, false)
                spinner.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
                    override fun onItemSelected(p: android.widget.AdapterView<*>?, v: View?, pos: Int, id: Long) {
                        val next = PermMode.entries[pos]
                        if (next != current) {
                            onChange(next)
                            repo.saveAll(apps)
                        }
                    }
                    override fun onNothingSelected(p: android.widget.AdapterView<*>?) {}
                }
            }

            setupSpin(b.spinCamera, app.permissions.camera) { app.permissions.camera = it }
            setupSpin(b.spinMic, app.permissions.microphone) { app.permissions.microphone = it }
            setupSpin(b.spinLocation, app.permissions.location) { app.permissions.location = it }

            b.switchFiles.setOnCheckedChangeListener(null)
            b.switchFiles.isChecked = app.permissions.files
            b.switchFiles.setOnCheckedChangeListener { _, checked ->
                app.permissions.files = checked
                repo.saveAll(apps)
            }
        }
    }

    inner class StorageAdapter : RecyclerView.Adapter<StorageAdapter.VH>() {
        inner class VH(val b: ItemStorageRowBinding) : RecyclerView.ViewHolder(b.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            VH(ItemStorageRowBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun getItemCount() = apps.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val app = apps[position]
            val b = holder.b
            val bundleBytes = repo.getBundleSizeBytes(app.id)
            val dataBytes = originSizes[app.getOrigin()] ?: 0L
            b.txtStorageAppName.text = app.name
            b.txtStorageBreakdown.text =
                "App: ${formatBytes(bundleBytes)}  •  Data (IDB/Cache): ${formatBytes(dataBytes)}"
            b.txtStorageTotal.text = formatBytes(bundleBytes + dataBytes)

            val iconFile = repo.getIconFile(app.id)
            if (iconFile.exists()) b.imgStorageIcon.setImageBitmap(BitmapFactory.decodeFile(iconFile.absolutePath))

            b.btnClearAppData.setOnClickListener {
                MaterialAlertDialogBuilder(this@MainActivity)
                    .setTitle("Clear ${app.name} Data?")
                    .setMessage("This wipes IndexedDB, localStorage, and cached web data for ${app.name} without uninstalling it.")
                    .setPositiveButton("Clear Data") { _, _ ->
                        WebStorage.getInstance().deleteOrigin(app.getOrigin())
                        Toast.makeText(this@MainActivity, "Cleared web data", Toast.LENGTH_SHORT).show()
                        refreshWebStorageSizes()
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
            }
        }
    }
}
