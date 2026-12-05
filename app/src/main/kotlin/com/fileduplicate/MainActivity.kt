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

    // Keep selections between picker launches. Some Android file providers
    // return only one URI even when EXTRA_ALLOW_MULTIPLE is requested.
    private val selectedFiles = ArrayList<PickedFile>()
    private val executor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    private lateinit var selectionSummary: TextView
    private lateinit var selectedFilesContainer: LinearLayout
    private lateinit var groupsContainer: LinearLayout
    private lateinit var statusText: TextView
    private lateinit var selectButton: Button
    private lateinit var clearButton: Button
    private lateinit var createButton: Button
    private lateinit var progressBar: ProgressBar

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildInterface()
        refreshSelection()
        statusText.text = "Tip: add files one at a time. Your previous selections will be kept."
    }

    override fun onDestroy() {
        executor.shutdownNow()
        super.onDestroy()
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST_PICK_FILES) {
            if (resultCode == RESULT_OK && data != null) {
                acceptPickedFiles(data)
            } else {
                statusText.text = "No new files were added. Your previous selection is unchanged."
            }
            return
        }
        if (requestCode == REQUEST_CREATE_ZIP && resultCode == RESULT_OK) {
            data?.data?.let(::createArchive)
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
            text = "Add files"
            setOnClickListener { openFilePicker() }
        }
        content.addView(selectButton, matchWidth())

        clearButton = Button(this).apply {
            text = "Clear selection"
            isEnabled = false
            setOnClickListener {
                selectedFiles.clear()
                statusText.text = "Selection cleared."
                refreshSelection()
            }
        }
        content.addView(clearButton, matchWidth().apply { topMargin = dp(6) })

        selectionSummary = TextView(this).apply {
            textSize = 14f
            setTextColor(Color.rgb(55, 63, 74))
            setPadding(0, dp(18), 0, dp(12))
        }
        content.addView(selectionSummary)

        content.addView(TextView(this).apply {
            text = "Selected files"
            textSize = 18f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.rgb(25, 31, 40))
            setPadding(0, dp(8), 0, dp(10))
        })

        selectedFilesContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        content.addView(selectedFilesContainer, matchWidth())

        content.addView(TextView(this).apply {
            text = "Duplicate filename groups"
            textSize = 18f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.rgb(25, 31, 40))
            setPadding(0, dp(16), 0, dp(10))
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
            text = "Add files repeatedly, including files from different folders. Only exact filename matches are included. Every copy is written into the ZIP root with its original name; no extra folders or numbered suffixes are added."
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
        // Read both result forms: providers may return a single data URI,
        // a ClipData collection, or both. LinkedHashSet removes URI repeats.
        val uris = LinkedHashSet<Uri>()
        data.data?.let(uris::add)
        data.clipData?.let { clip ->
            for (index in 0 until clip.itemCount) {
                clip.getItemAt(index).uri?.let(uris::add)
            }
        }

        var addedCount = 0
        var alreadySelectedCount = 0
        uris.forEach { uri ->
            if (selectedFiles.any { it.uri == uri }) {
                alreadySelectedCount++
                return@forEach
            }

            val name = displayName(uri)
            if (name.isNotBlank()) {
                selectedFiles.add(PickedFile(uri, name))
                addedCount++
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

        statusText.text = when {
            addedCount > 0 -> {
                "Added " + addedCount.toString() + " file(s). Tap Add files again to choose more; previous selections are kept."
            }
            alreadySelectedCount > 0 -> "Those file(s) are already in the selection."
            else -> "No readable files were added."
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

        selectedFilesContainer.removeAllViews()
        if (selectedFiles.isEmpty()) {
            selectedFilesContainer.addView(infoText("No files added yet. Tap Add files to begin."))
        } else {
            selectedFiles.forEachIndexed { index, file ->
                selectedFilesContainer.addView(
                    infoText((index + 1).toString() + ". " + file.name, Color.rgb(37, 47, 60)),
                    matchWidth().apply { bottomMargin = dp(4) }
                )
            }
        }

        groupsContainer.removeAllViews()
        if (groups.isEmpty()) {
            groupsContainer.addView(
                infoText(
                    if (selectedFiles.isEmpty()) {
                        "Add files to detect repeated filenames."
                    } else {
                        "No duplicate filenames found yet. Add another file with an exact matching name."
                    }
                )
            )
        } else {
            groups.forEach { (name, files) ->
                groupsContainer.addView(
                    infoText(name + "   •   " + files.size.toString() + " copies", Color.rgb(37, 47, 60)),
                    matchWidth().apply { bottomMargin = dp(7) }
                )
            }
        }

        clearButton.isEnabled = selectedFiles.isNotEmpty()
        createButton.isEnabled = groups.isNotEmpty()
    }

    private fun infoText(value: String, color: Int = Color.rgb(105, 113, 124)) =
        TextView(this).apply {
            text = value
            textSize = 14f
            setTextColor(color)
            setPadding(dp(10), dp(9), dp(10), dp(9))
            setBackgroundColor(Color.WHITE)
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
        clearButton.isEnabled = !busy && selectedFiles.isNotEmpty()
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
