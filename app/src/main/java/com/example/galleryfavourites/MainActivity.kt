package com.example.galleryfavourites

import android.Manifest
import android.content.ContentResolver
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
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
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
    private lateinit var selectDirButton: Button
    private lateinit var exportButton: Button
    private lateinit var exportCsvButton: Button
    private var selectedDirectoryUri: Uri? = null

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
            updateStatus("Directory selected. Ready to export.")
            exportButton.isEnabled = true
            exportCsvButton.isEnabled = true
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        statusText = findViewById(R.id.statusText)
        selectDirButton = findViewById(R.id.selectDirButton)
        exportButton = findViewById(R.id.exportButton)
        exportCsvButton = findViewById(R.id.exportCsvButton)

        selectDirButton.setOnClickListener {
            selectDirectoryLauncher.launch(null)
        }

        exportButton.setOnClickListener {
            exportFavourites()
        }

        exportCsvButton.setOnClickListener {
            exportFavouritesCsv()
        }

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

    private fun updateStatus(message: String) {
        runOnUiThread {
            statusText.text = message
        }
    }
}
