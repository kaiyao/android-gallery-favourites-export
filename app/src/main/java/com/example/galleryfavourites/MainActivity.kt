package com.example.galleryfavourites

import android.Manifest
import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class MediaItem(
    val type: String,
    val displayName: String,
    val path: String,
    val lastModified: Long,
    val size: Long
)

class MainActivity : AppCompatActivity() {
    private lateinit var statusText: TextView
    private lateinit var directoryPathText: TextView
    private lateinit var selectDirButton: Button
    private lateinit var exportButton: Button
    private lateinit var exportCsvButton: Button
    private lateinit var importCsvButton: Button
    private var selectedDirectoryUri: Uri? = null
    private var pendingFilesToMark: List<String> = emptyList()

    companion object {
        private const val PREFS_NAME = "GalleryFavouritesPrefs"
        private const val KEY_DIRECTORY_URI = "selected_directory_uri"
    }

    private val requestPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        val allGranted = permissions.entries.all { it.value }
        if (allGranted) {
            updateStatus("Permissions granted. Select a directory to export to.")
            selectDirButton.isEnabled = true
        } else {
            updateStatus("Permissions denied. Cannot access media files.")
        }
    }

    private val selectDirectoryLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri: Uri? ->
        uri?.let {
            selectedDirectoryUri = it
            contentResolver.takePersistableUriPermission(
                it,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
            saveSelectedDirectory(it)
            updateDirectoryDisplay(it)
            updateStatus("Directory selected. Ready to export or import.")
            exportButton.isEnabled = true
            exportCsvButton.isEnabled = true
            importCsvButton.isEnabled = true
        }
    }

    private val selectCsvFileLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        uri?.let {
            importCsvFile(it)
        }
    }

    private val writeRequestLauncher = registerForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK) {
            updateStatus("Permission granted. Marking files...")
            markFilesAsFavourites(pendingFilesToMark)
        } else {
            updateStatus("Permission denied. Cannot mark files as favourites.")
            Toast.makeText(
                this,
                "Permission denied to modify files",
                Toast.LENGTH_SHORT
            ).show()
            importCsvButton.isEnabled = true
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        statusText = findViewById(R.id.statusText)
        directoryPathText = findViewById(R.id.directoryPathText)
        selectDirButton = findViewById(R.id.selectDirButton)
        exportButton = findViewById(R.id.exportButton)
        exportCsvButton = findViewById(R.id.exportCsvButton)
        importCsvButton = findViewById(R.id.importCsvButton)

        selectDirButton.setOnClickListener {
            selectDirectoryLauncher.launch(null)
        }

        exportButton.setOnClickListener {
            exportFavourites()
        }

        exportCsvButton.setOnClickListener {
            exportFavouritesCsv()
        }

        importCsvButton.setOnClickListener {
            selectCsvFile()
        }

        loadSavedDirectory()
        checkAndRequestPermissions()
    }

    private fun checkAndRequestPermissions() {
        val permissions = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            arrayOf(
                Manifest.permission.READ_MEDIA_IMAGES,
                Manifest.permission.READ_MEDIA_VIDEO
            )
        } else {
            arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        }

        val allGranted = permissions.all {
            ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
        }

        if (allGranted) {
            updateStatus("Ready. Select a directory to export to.")
            selectDirButton.isEnabled = true
        } else {
            updateStatus("Requesting permissions...")
            requestPermissionLauncher.launch(permissions)
        }
    }

    private fun exportFavourites() {
        val dirUri = selectedDirectoryUri
        if (dirUri == null) {
            Toast.makeText(this, "Please select a directory first", Toast.LENGTH_SHORT).show()
            return
        }

        exportButton.isEnabled = false
        updateStatus("Scanning for favourite items...")

        lifecycleScope.launch {
            try {
                val favourites = fetchFavouriteItems()

                if (favourites.isEmpty()) {
                    updateStatus("No favourite items found.")
                    Toast.makeText(
                        this@MainActivity,
                        "No favourite items found",
                        Toast.LENGTH_SHORT
                    ).show()
                    exportButton.isEnabled = true
                    return@launch
                }

                updateStatus("Found ${favourites.size} favourite items. Writing to file...")

                val success = writeToFile(dirUri, favourites)

                if (success) {
                    updateStatus("Successfully exported ${favourites.size} favourite items!")
                    Toast.makeText(
                        this@MainActivity,
                        "Export completed successfully",
                        Toast.LENGTH_SHORT
                    ).show()
                } else {
                    updateStatus("Failed to write file.")
                    Toast.makeText(
                        this@MainActivity,
                        "Failed to write file",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            } catch (e: Exception) {
                updateStatus("Error: ${e.message}")
                Toast.makeText(
                    this@MainActivity,
                    "Error: ${e.message}",
                    Toast.LENGTH_SHORT
                ).show()
            } finally {
                exportButton.isEnabled = true
            }
        }
    }

    private suspend fun fetchFavouriteItems(): List<String> = withContext(Dispatchers.IO) {
        val items = fetchFavouriteMediaItems()
        items.map { item ->
            "[${item.type}] ${item.displayName}: ${item.path}"
        }
    }

    private suspend fun fetchFavouriteMediaItems(): List<MediaItem> = withContext(Dispatchers.IO) {
        val favourites = mutableListOf<MediaItem>()

        val projection = arrayOf(
            MediaStore.Files.FileColumns._ID,
            MediaStore.Files.FileColumns.DATA,
            MediaStore.Files.FileColumns.MEDIA_TYPE,
            MediaStore.Files.FileColumns.DISPLAY_NAME,
            MediaStore.Files.FileColumns.IS_FAVORITE,
            MediaStore.Files.FileColumns.DATE_MODIFIED,
            MediaStore.Files.FileColumns.SIZE
        )

        val selection = "${MediaStore.Files.FileColumns.IS_FAVORITE} = 1 AND " +
                "(${MediaStore.Files.FileColumns.MEDIA_TYPE} = ${MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE} OR " +
                "${MediaStore.Files.FileColumns.MEDIA_TYPE} = ${MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO})"

        val sortOrder = "${MediaStore.Files.FileColumns.DATE_ADDED} DESC"

        val queryUri = MediaStore.Files.getContentUri("external")

        contentResolver.query(
            queryUri,
            projection,
            selection,
            null,
            sortOrder
        )?.use { cursor ->
            val dataColumn = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DATA)
            val displayNameColumn = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DISPLAY_NAME)
            val mediaTypeColumn = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.MEDIA_TYPE)
            val dateModifiedColumn = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DATE_MODIFIED)
            val sizeColumn = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.SIZE)

            while (cursor.moveToNext()) {
                val filePath = cursor.getString(dataColumn)
                val displayName = cursor.getString(displayNameColumn)
                val mediaType = cursor.getInt(mediaTypeColumn)
                val dateModified = cursor.getLong(dateModifiedColumn)
                val size = cursor.getLong(sizeColumn)

                val typeString = when (mediaType) {
                    MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE -> "IMAGE"
                    MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO -> "VIDEO"
                    else -> "OTHER"
                }

                favourites.add(
                    MediaItem(
                        type = typeString,
                        displayName = displayName,
                        path = filePath,
                        lastModified = dateModified * 1000,
                        size = size
                    )
                )
            }
        }

        favourites
    }

    private suspend fun writeToFile(directoryUri: Uri, items: List<String>): Boolean =
        withContext(Dispatchers.IO) {
            try {
                val timestamp = SimpleDateFormat(
                    "yyyy-MM-dd_HH-mm-ss",
                    Locale.getDefault()
                ).format(Date())
                val fileName = "favourites_$timestamp.txt"

                val treeDocumentId = DocumentsContract.getTreeDocumentId(directoryUri)
                val parentDocumentUri = DocumentsContract.buildDocumentUriUsingTree(
                    directoryUri,
                    treeDocumentId
                )

                val docUri = DocumentsContract.createDocument(
                    contentResolver,
                    parentDocumentUri,
                    "text/plain",
                    fileName
                )

                docUri?.let { uri ->
                    contentResolver.openOutputStream(uri)?.use { outputStream ->
                        val header = "Gallery Favourites Export\n" +
                                "Generated: ${SimpleDateFormat(
                                    "yyyy-MM-dd HH:mm:ss",
                                    Locale.getDefault()
                                ).format(Date())}\n" +
                                "Total items: ${items.size}\n" +
                                "${"-".repeat(80)}\n\n"

                        outputStream.write(header.toByteArray())

                        items.forEachIndexed { index, item ->
                            outputStream.write("${index + 1}. $item\n".toByteArray())
                        }

                        true
                    } ?: false
                } ?: false
            } catch (e: Exception) {
                e.printStackTrace()
                false
            }
        }

    private fun exportFavouritesCsv() {
        val dirUri = selectedDirectoryUri
        if (dirUri == null) {
            Toast.makeText(this, "Please select a directory first", Toast.LENGTH_SHORT).show()
            return
        }

        exportCsvButton.isEnabled = false
        updateStatus("Scanning for favourite items...")

        lifecycleScope.launch {
            try {
                val favourites = fetchFavouriteMediaItems()

                if (favourites.isEmpty()) {
                    updateStatus("No favourite items found.")
                    Toast.makeText(
                        this@MainActivity,
                        "No favourite items found",
                        Toast.LENGTH_SHORT
                    ).show()
                    exportCsvButton.isEnabled = true
                    return@launch
                }

                updateStatus("Found ${favourites.size} favourite items. Writing CSV...")

                val success = writeToCsvFile(dirUri, favourites)

                if (success) {
                    updateStatus("Successfully exported ${favourites.size} favourite items to CSV!")
                    Toast.makeText(
                        this@MainActivity,
                        "CSV export completed successfully",
                        Toast.LENGTH_SHORT
                    ).show()
                } else {
                    updateStatus("Failed to write CSV file.")
                    Toast.makeText(
                        this@MainActivity,
                        "Failed to write CSV file",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            } catch (e: Exception) {
                updateStatus("Error: ${e.message}")
                Toast.makeText(
                    this@MainActivity,
                    "Error: ${e.message}",
                    Toast.LENGTH_SHORT
                ).show()
            } finally {
                exportCsvButton.isEnabled = true
            }
        }
    }

    private suspend fun writeToCsvFile(directoryUri: Uri, items: List<MediaItem>): Boolean =
        withContext(Dispatchers.IO) {
            try {
                val timestamp = SimpleDateFormat(
                    "yyyy-MM-dd_HH-mm-ss",
                    Locale.getDefault()
                ).format(Date())
                val fileName = "favourites_$timestamp.csv"

                val treeDocumentId = DocumentsContract.getTreeDocumentId(directoryUri)
                val parentDocumentUri = DocumentsContract.buildDocumentUriUsingTree(
                    directoryUri,
                    treeDocumentId
                )

                val docUri = DocumentsContract.createDocument(
                    contentResolver,
                    parentDocumentUri,
                    "text/csv",
                    fileName
                )

                docUri?.let { uri ->
                    contentResolver.openOutputStream(uri)?.use { outputStream ->
                        val dateFormatter = SimpleDateFormat(
                            "yyyy-MM-dd HH:mm:ss",
                            Locale.getDefault()
                        )

                        val header = "Type,Display Name,Path,Last Modified,File Size (bytes)\n"
                        outputStream.write(header.toByteArray())

                        items.forEach { item ->
                            val lastModifiedDate = dateFormatter.format(Date(item.lastModified))
                            val escapedName = item.displayName.replace("\"", "\"\"")
                            val escapedPath = item.path.replace("\"", "\"\"")

                            val line = "${item.type},\"$escapedName\",\"$escapedPath\",$lastModifiedDate,${item.size}\n"
                            outputStream.write(line.toByteArray())
                        }

                        true
                    } ?: false
                } ?: false
            } catch (e: Exception) {
                e.printStackTrace()
                false
            }
        }

    private fun selectCsvFile() {
        selectCsvFileLauncher.launch(arrayOf("text/csv", "text/comma-separated-values", "text/plain"))
    }

    private fun importCsvFile(csvUri: Uri) {
        importCsvButton.isEnabled = false
        updateStatus("Reading CSV file...")

        lifecycleScope.launch {
            try {
                val pathsFromCsv = readCsvFile(csvUri)

                if (pathsFromCsv.isEmpty()) {
                    updateStatus("No valid file paths found in CSV.")
                    Toast.makeText(
                        this@MainActivity,
                        "No valid file paths found in CSV",
                        Toast.LENGTH_SHORT
                    ).show()
                    importCsvButton.isEnabled = true
                    return@launch
                }

                updateStatus("Checking favourite status for ${pathsFromCsv.size} files...")

                val nonFavourites = checkNonFavouriteFiles(pathsFromCsv)

                if (nonFavourites.isEmpty()) {
                    updateStatus("All files are already marked as favourites!")
                    Toast.makeText(
                        this@MainActivity,
                        "All files are already favourites",
                        Toast.LENGTH_SHORT
                    ).show()
                    importCsvButton.isEnabled = true
                    return@launch
                }

                showImportConfirmationDialog(nonFavourites)

            } catch (e: Exception) {
                updateStatus("Error reading CSV: ${e.message}")
                Toast.makeText(
                    this@MainActivity,
                    "Error: ${e.message}",
                    Toast.LENGTH_SHORT
                ).show()
                importCsvButton.isEnabled = true
            }
        }
    }

    private suspend fun readCsvFile(uri: Uri): List<String> = withContext(Dispatchers.IO) {
        val paths = mutableListOf<String>()
        try {
            contentResolver.openInputStream(uri)?.use { inputStream ->
                BufferedReader(InputStreamReader(inputStream)).use { reader ->
                    var isFirstLine = true
                    var line: String?
                    while (reader.readLine().also { line = it } != null) {
                        if (isFirstLine) {
                            isFirstLine = false
                            continue
                        }

                        line?.let { csvLine ->
                            val parts = parseCsvLine(csvLine)
                            if (parts.size >= 3) {
                                val path = parts[2]
                                if (path.isNotEmpty()) {
                                    paths.add(path)
                                }
                            }
                        }
                    }
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
        paths
    }

    private fun parseCsvLine(line: String): List<String> {
        val result = mutableListOf<String>()
        var current = StringBuilder()
        var inQuotes = false

        for (i in line.indices) {
            val char = line[i]
            when {
                char == '"' && (i + 1 < line.length && line[i + 1] == '"') -> {
                    current.append('"')
                    i.plus(1)
                }
                char == '"' -> {
                    inQuotes = !inQuotes
                }
                char == ',' && !inQuotes -> {
                    result.add(current.toString())
                    current = StringBuilder()
                }
                else -> {
                    current.append(char)
                }
            }
        }
        result.add(current.toString())
        return result
    }

    private suspend fun checkNonFavouriteFiles(paths: List<String>): List<String> =
        withContext(Dispatchers.IO) {
            val nonFavourites = mutableListOf<String>()

            paths.forEach { path ->
                val isFavourite = checkIfFileIsFavourite(path)
                if (!isFavourite) {
                    nonFavourites.add(path)
                }
            }

            nonFavourites
        }

    private fun checkIfFileIsFavourite(filePath: String): Boolean {
        val projection = arrayOf(
            MediaStore.Files.FileColumns._ID,
            MediaStore.Files.FileColumns.IS_FAVORITE
        )

        val selection = "${MediaStore.Files.FileColumns.DATA} = ?"
        val selectionArgs = arrayOf(filePath)

        contentResolver.query(
            MediaStore.Files.getContentUri("external"),
            projection,
            selection,
            selectionArgs,
            null
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                val isFavColumn = cursor.getColumnIndex(MediaStore.Files.FileColumns.IS_FAVORITE)
                if (isFavColumn >= 0) {
                    return cursor.getInt(isFavColumn) == 1
                }
            }
        }

        return false
    }

    private fun showImportConfirmationDialog(files: List<String>) {
        val dialogView = layoutInflater.inflate(R.layout.dialog_import_preview, null)
        val fileListText = dialogView.findViewById<TextView>(R.id.fileListText)
        val dialogMessage = dialogView.findViewById<TextView>(R.id.dialogMessage)

        dialogMessage.text = "The following ${files.size} file(s) are not currently marked as favourites. Do you want to mark them?"

        fileListText.text = files.joinToString("\n") { path ->
            "• ${path.substringAfterLast("/")}"
        }

        AlertDialog.Builder(this)
            .setView(dialogView)
            .setPositiveButton(R.string.mark_favourites) { dialog, _ ->
                pendingFilesToMark = files
                requestWritePermissionAndMark(files)
                dialog.dismiss()
            }
            .setNegativeButton(R.string.cancel) { dialog, _ ->
                updateStatus("Import cancelled.")
                importCsvButton.isEnabled = true
                dialog.dismiss()
            }
            .setCancelable(false)
            .show()
    }

    private fun requestWritePermissionAndMark(files: List<String>) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            lifecycleScope.launch {
                val uris = getUrisForFiles(files)
                if (uris.isEmpty()) {
                    updateStatus("Could not find files in MediaStore.")
                    Toast.makeText(
                        this@MainActivity,
                        "Files not found in MediaStore",
                        Toast.LENGTH_SHORT
                    ).show()
                    importCsvButton.isEnabled = true
                    return@launch
                }

                try {
                    val writeRequest = MediaStore.createWriteRequest(contentResolver, uris)
                    val intentSenderRequest = IntentSenderRequest.Builder(writeRequest.intentSender).build()
                    writeRequestLauncher.launch(intentSenderRequest)
                } catch (e: Exception) {
                    updateStatus("Error requesting permission: ${e.message}")
                    importCsvButton.isEnabled = true
                }
            }
        } else {
            markFilesAsFavourites(files)
        }
    }

    private suspend fun getUrisForFiles(paths: List<String>): List<Uri> = withContext(Dispatchers.IO) {
        val uris = mutableListOf<Uri>()
        paths.forEach { path ->
            val fileInfo = getFileIdAndTypeFromPath(path)
            if (fileInfo != null) {
                val baseUri = when (fileInfo.second) {
                    MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE ->
                        MediaStore.Images.Media.getContentUri("external")
                    MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO ->
                        MediaStore.Video.Media.getContentUri("external")
                    else -> null
                }

                if (baseUri != null) {
                    val uri = ContentUris.withAppendedId(baseUri, fileInfo.first)
                    uris.add(uri)
                }
            }
        }
        uris
    }

    private fun markFilesAsFavourites(files: List<String>) {
        updateStatus("Marking ${files.size} files as favourites...")

        lifecycleScope.launch {
            try {
                val marked = markFiles(files)

                updateStatus("Successfully marked $marked of ${files.size} files as favourites!")
                Toast.makeText(
                    this@MainActivity,
                    "Marked $marked files as favourites",
                    Toast.LENGTH_LONG
                ).show()
            } catch (e: Exception) {
                updateStatus("Error marking files: ${e.message}")
                Toast.makeText(
                    this@MainActivity,
                    "Error: ${e.message}",
                    Toast.LENGTH_SHORT
                ).show()
            } finally {
                importCsvButton.isEnabled = true
            }
        }
    }

    private suspend fun markFiles(paths: List<String>): Int = withContext(Dispatchers.IO) {
        var successCount = 0

        paths.forEach { path ->
            val fileInfo = getFileIdAndTypeFromPath(path)
            if (fileInfo != null) {
                val success = setFileFavourite(fileInfo.first, fileInfo.second, true)
                if (success) {
                    successCount++
                }
            }
        }

        successCount
    }

    private fun getFileIdFromPath(filePath: String): Long? {
        return getFileIdAndTypeFromPath(filePath)?.first
    }

    private fun getFileIdAndTypeFromPath(filePath: String): Pair<Long, Int>? {
        val projection = arrayOf(
            MediaStore.Files.FileColumns._ID,
            MediaStore.Files.FileColumns.MEDIA_TYPE
        )
        val selection = "${MediaStore.Files.FileColumns.DATA} = ?"
        val selectionArgs = arrayOf(filePath)

        contentResolver.query(
            MediaStore.Files.getContentUri("external"),
            projection,
            selection,
            selectionArgs,
            null
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                val idColumn = cursor.getColumnIndex(MediaStore.Files.FileColumns._ID)
                val typeColumn = cursor.getColumnIndex(MediaStore.Files.FileColumns.MEDIA_TYPE)
                if (idColumn >= 0 && typeColumn >= 0) {
                    return Pair(cursor.getLong(idColumn), cursor.getInt(typeColumn))
                }
            }
        }

        return null
    }

    private fun setFileFavourite(fileId: Long, mediaType: Int, isFavourite: Boolean): Boolean {
        return try {
            val baseUri = when (mediaType) {
                MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE ->
                    MediaStore.Images.Media.getContentUri("external")
                MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO ->
                    MediaStore.Video.Media.getContentUri("external")
                else -> MediaStore.Files.getContentUri("external")
            }

            val uri = ContentUris.withAppendedId(baseUri, fileId)

            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.IS_FAVORITE, if (isFavourite) 1 else 0)
            }

            val updated = contentResolver.update(uri, values, null, null)
            updated > 0
        } catch (e: Exception) {
            e.printStackTrace()
            false
        }
    }

    private fun updateStatus(message: String) {
        runOnUiThread {
            statusText.text = message
        }
    }

    private fun saveSelectedDirectory(uri: Uri) {
        val prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
        prefs.edit().putString(KEY_DIRECTORY_URI, uri.toString()).apply()
    }

    private fun loadSavedDirectory() {
        val prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
        val uriString = prefs.getString(KEY_DIRECTORY_URI, null)

        if (uriString != null) {
            try {
                val uri = Uri.parse(uriString)
                val persistedUris = contentResolver.persistedUriPermissions

                val hasPermission = persistedUris.any { permission ->
                    permission.uri == uri &&
                    permission.isReadPermission &&
                    permission.isWritePermission
                }

                if (hasPermission) {
                    selectedDirectoryUri = uri
                    updateDirectoryDisplay(uri)
                    exportButton.isEnabled = true
                    exportCsvButton.isEnabled = true
                    importCsvButton.isEnabled = true
                    updateStatus("Ready to export or import.")
                } else {
                    prefs.edit().remove(KEY_DIRECTORY_URI).apply()
                    updateDirectoryDisplay(null)
                }
            } catch (e: Exception) {
                e.printStackTrace()
                prefs.edit().remove(KEY_DIRECTORY_URI).apply()
                updateDirectoryDisplay(null)
            }
        } else {
            updateDirectoryDisplay(null)
        }
    }

    private fun updateDirectoryDisplay(uri: Uri?) {
        directoryPathText.text = if (uri != null) {
            getDirectoryPathFromUri(uri)
        } else {
            getString(R.string.no_directory_selected)
        }
    }

    private fun getDirectoryPathFromUri(uri: Uri): String {
        return try {
            val docId = DocumentsContract.getTreeDocumentId(uri)
            val split = docId.split(":")
            if (split.size >= 2) {
                val type = split[0]
                val path = split[1]
                when (type) {
                    "primary" -> "Internal Storage/$path"
                    else -> "$type/$path"
                }
            } else {
                docId
            }
        } catch (e: Exception) {
            uri.path ?: "Unknown path"
        }
    }
}
