package com.fileduplicate

import android.app.Activity
import android.content.Intent
import android.database.Cursor
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.IOException
import java.util.LinkedHashSet
import java.util.concurrent.Executors

class MainActivity : Activity() {
    private data class PickedFile(val uri: Uri, val name: String)

    private val selectedFiles = ArrayList<PickedFile>()
    private val executor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    private lateinit var selectionSummary: TextView
    private lateinit var groupsContainer: LinearLayout
    private lateinit var statusText: TextView
    private lateinit var selectButton: Button
    private lateinit var createButton: Button
    private lateinit var progressBar: ProgressBar

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildInterface()
        refreshSelection()
    }

    override fun onDestroy() {
        executor.shutdownNow()
        super.onDestroy()
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK || data == null) return

        when (requestCode) {
            REQUEST_PICK_FILES -> acceptPickedFiles(data)
            REQUEST_CREATE_ZIP -> data.data?.let(::createArchive)
        }
    }

    private fun buildInterface() {
        val scroll = ScrollView(this).apply {
            setFillViewport(true)
            setBackgroundColor(Color.rgb(246, 247, 249))
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(28), dp(22), dp(28))
        }
        scroll.addView(content)

        content.addView(TextView(this).apply {
            text = "File Duplicate"
            textSize = 28f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.rgb(25, 31, 40))
        })
        content.addView(TextView(this).apply {
            text = "Collect files with repeated names into one ZIP archive."
            textSize = 15f
            setTextColor(Color.rgb(86, 94, 105))
            setPadding(0, dp(8), 0, dp(18))
        })

        selectButton = Button(this).apply {
            text = "Select files"
            setOnClickListener { openFilePicker() }
        }
        content.addView(selectButton, matchWidth())

        selectionSummary = TextView(this).apply {
            textSize = 14f
            setTextColor(Color.rgb(55, 63, 74))
            setPadding(0, dp(18), 0, dp(12))
        }
        content.addView(selectionSummary)

        content.addView(TextView(this).apply {
            text = "Duplicate filename groups"
            textSize = 18f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.rgb(25, 31, 40))
            setPadding(0, dp(8), 0, dp(10))
        })

        groupsContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        content.addView(groupsContainer, matchWidth())

        createButton = Button(this).apply {
            text = "Create ZIP"
            isEnabled = false
            setOnClickListener { openSavePicker() }
        }
        content.addView(createButton, matchWidth().apply { topMargin = dp(18) })

        progressBar = ProgressBar(this).apply {
            visibility = View.GONE
            isIndeterminate = true
        }
        content.addView(progressBar, LinearLayout.LayoutParams(dp(36), dp(36)).apply {
            topMargin = dp(14)
        })

        statusText = TextView(this).apply {
            textSize = 14f
            setTextColor(Color.rgb(69, 78, 90))
            setPadding(0, dp(12), 0, dp(8))
        }
        content.addView(statusText)

        content.addView(TextView(this).apply {
            text = "Only exact filename matches are included. Every copy is written into the ZIP root with the original name; no extra folders or numbered suffixes are added."
            textSize = 13f
            setTextColor(Color.rgb(105, 113, 124))
            setPadding(0, dp(14), 0, 0)
        })

        setContentView(scroll)
    }

    private fun openFilePicker() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        }
        startActivityForResult(intent, REQUEST_PICK_FILES)
    }

    private fun openSavePicker() {
        if (duplicateGroups().isEmpty()) return
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/zip"
            putExtra(Intent.EXTRA_TITLE, "FileDuplicate.zip")
        }
        startActivityForResult(intent, REQUEST_CREATE_ZIP)
    }

    private fun acceptPickedFiles(data: Intent) {
        val uris = LinkedHashSet<Uri>()
        val clip = data.clipData
        if (clip != null) {
            for (index in 0 until clip.itemCount) {
                clip.getItemAt(index).uri?.let(uris::add)
            }
        } else {
            data.data?.let(uris::add)
        }

        selectedFiles.clear()
        uris.forEach { uri ->
            val name = displayName(uri)
            if (name.isNotBlank()) {
                selectedFiles.add(PickedFile(uri, name))
                try {
                    contentResolver.takePersistableUriPermission(
                        uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                } catch (_: SecurityException) {
                    // Some document providers grant only a temporary read permission.
                } catch (_: IllegalArgumentException) {
                    // The provider does not support persistable permissions.
                }
            }
        }

        statusText.text = if (selectedFiles.isEmpty()) {
            "No files were selected."
        } else {
            "Selection ready. Review the duplicate groups below."
        }
        refreshSelection()
    }

    private fun displayName(uri: Uri): String {
        var result: String? = null
        var cursor: Cursor? = null
        try {
            cursor = contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME),
                null,
                null,
                null
            )
            if (cursor != null && cursor.moveToFirst()) {
                val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (index >= 0) result = cursor.getString(index)
            }
        } catch (_: Exception) {
            // Fall back to the last URI segment when metadata is unavailable.
        } finally {
            cursor?.close()
        }
        return result?.takeIf { it.isNotBlank() }
            ?: uri.lastPathSegment?.substringAfterLast(':').orEmpty()
    }

    private fun duplicateGroups(): Map<String, List<PickedFile>> {
        return selectedFiles
            .groupBy { it.name }
            .filterValues { it.size >= 2 }
            .toSortedMap()
    }

    private fun refreshSelection() {
        val groups = duplicateGroups()
        val duplicateFileCount = groups.values.sumOf { it.size }
        selectionSummary.text = selectedFiles.size.toString() +
            " files selected  •  " + groups.size.toString() +
            " duplicate groups  •  " + duplicateFileCount.toString() +
            " duplicate entries"

        groupsContainer.removeAllViews()
        if (groups.isEmpty()) {
            groupsContainer.addView(TextView(this).apply {
                text = if (selectedFiles.isEmpty()) {
                    "Select multiple files to detect repeated filenames."
                } else {
                    "No duplicate filenames found. Select files that share an exact name."
                }
                textSize = 14f
                setTextColor(Color.rgb(105, 113, 124))
                setPadding(0, dp(4), 0, dp(8))
            })
        } else {
            groups.forEach { (name, files) ->
                groupsContainer.addView(TextView(this).apply {
                    text = name + "   •   " + files.size.toString() + " copies"
                    textSize = 15f
                    setTextColor(Color.rgb(37, 47, 60))
                    setPadding(dp(12), dp(12), dp(12), dp(12))
                    setBackgroundColor(Color.WHITE)
                }, matchWidth().apply { bottomMargin = dp(7) })
            }
        }
        createButton.isEnabled = groups.isNotEmpty()
    }

    private fun createArchive(outputUri: Uri) {
        val groups = duplicateGroups()
        val filesToWrite = groups.values.flatten()
        if (filesToWrite.isEmpty()) return

        setBusy(true)
        statusText.text = "Creating ZIP..."
        executor.execute {
            try {
                val output = contentResolver.openOutputStream(outputUri, "w")
                    ?: throw IOException("The selected destination could not be opened.")

                RawDuplicateZipWriter(output).use { writer ->
                    filesToWrite.forEach { file ->
                        val input = contentResolver.openInputStream(file.uri)
                            ?: throw IOException("Could not open " + file.name + ".")
                        input.use { writer.addEntry(file.name, it) }
                    }
                    writer.finish()
                }

                mainHandler.post {
                    setBusy(false)
                    statusText.text = "Created ZIP with " + filesToWrite.size.toString() +
                        " entries across " + groups.size.toString() + " duplicate groups."
                    Toast.makeText(this, "ZIP created successfully.", Toast.LENGTH_SHORT).show()
                }
            } catch (error: Exception) {
                mainHandler.post {
                    setBusy(false)
                    statusText.text = "Could not create ZIP: " + (error.message ?: "I/O error")
                    Toast.makeText(this, "ZIP creation failed.", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun setBusy(busy: Boolean) {
        selectButton.isEnabled = !busy
        createButton.isEnabled = !busy && duplicateGroups().isNotEmpty()
        progressBar.visibility = if (busy) View.VISIBLE else View.GONE
    }

    private fun matchWidth() = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,
        LinearLayout.LayoutParams.WRAP_CONTENT
    )

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    private companion object {
        const val REQUEST_PICK_FILES = 100
        const val REQUEST_CREATE_ZIP = 101
    }
}
