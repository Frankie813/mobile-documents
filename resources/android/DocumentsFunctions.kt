package com.studylink.documents

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.util.Log
import android.webkit.MimeTypeMap
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.FileProvider
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import com.nativephp.mobile.bridge.BridgeFunction
import com.nativephp.mobile.utils.NativeActionCoordinator
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Functions related to opening and picking local documents.
 * Namespace: "Documents.*"
 */
object DocumentsFunctions {

    private const val TAG = "DocumentsFunctions"

    /**
     * The PHP event class the picker dispatches its result to. The runtime
     * string is `StudyLink\Documents\Events\DocumentPicked`; the backslashes
     * are doubled in Kotlin source (the same idiom the local-notifications
     * plugin uses for its `NativePHP\...\PermissionGranted` event).
     */
    private const val DOCUMENT_PICKED_EVENT = "StudyLink\\Documents\\Events\\DocumentPicked"

    /** Staged copies older than this are swept on the next Open call. */
    private const val STAGED_TTL_MS = 60L * 60L * 1000L

    /** Sub-directory of cacheDir that FileProvider's cache-path serves. */
    private const val STAGING_DIR = "documents_view"

    /** Fragment tag for the headless picker host. */
    private const val PICKER_FRAGMENT_TAG = "DocumentsPickerFragment"

    /** Instance-state key the picker fragment keeps its destination under. */
    private const val STATE_DESTINATION_DIR = "documents_destination_dir"

    /**
     * Open a local file in the OS document preview (ACTION_VIEW).
     *
     * The core app's FileProvider only serves cache-path, so the file is first
     * staged into `cacheDir/documents_view` and handed over as a content:// URI
     * with a temporary read grant.
     *
     * Parameters:
     *   - path: string - Absolute path to the file to open (required)
     *   - mime: string (optional) - MIME type; inferred from the extension if absent
     *
     * Returns:
     *   - success: boolean
     * Error map (mobile-share style):
     *   - error: string
     */
    class Open(private val context: Context) : BridgeFunction {
        override fun execute(parameters: Map<String, Any>): Map<String, Any> {
            val path = parameters["path"] as? String
            val explicitMime = parameters["mime"] as? String

            Log.d(TAG, "Open requested - path: $path, mime: $explicitMime")

            if (path.isNullOrEmpty()) {
                Log.e(TAG, "path parameter is required")
                return mapOf("error" to "path parameter is required")
            }

            val source = File(path)
            if (!source.exists()) {
                Log.e(TAG, "File does not exist: $path")
                return mapOf("error" to "File does not exist: $path")
            }

            val mimeType = if (!explicitMime.isNullOrEmpty()) {
                explicitMime
            } else {
                inferMimeType(source.extension)
            }

            try {
                cleanupOldStagedFiles(context)

                val stagingDir = File(context.cacheDir, STAGING_DIR)
                stagingDir.mkdirs()

                val staged = File(stagingDir, source.name)
                source.inputStream().use { input ->
                    staged.outputStream().use { output ->
                        input.copyTo(output)
                    }
                }

                val uri = FileProvider.getUriForFile(
                    context,
                    "${context.packageName}.fileprovider",
                    staged
                )

                val intent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, mimeType)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }

                context.startActivity(intent)
                Log.d(TAG, "Opened document: ${source.name} ($mimeType)")

                return mapOf("success" to true)
            } catch (e: ActivityNotFoundException) {
                Log.e(TAG, "No app can open $mimeType: ${e.message}", e)
                return mapOf("error" to "No app installed that can open $mimeType")
            } catch (e: Exception) {
                Log.e(TAG, "Error opening document: ${e.message}", e)
                return mapOf("error" to (e.message ?: "Unknown error"))
            }
        }

        /** Sweep staged copies older than one hour (mirrors ShareFunctions). */
        private fun cleanupOldStagedFiles(context: Context) {
            try {
                val stagingDir = File(context.cacheDir, STAGING_DIR)
                if (!stagingDir.exists()) return

                val cutoff = System.currentTimeMillis() - STAGED_TTL_MS
                stagingDir.listFiles()?.forEach { file ->
                    if (file.lastModified() < cutoff) {
                        file.delete()
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error cleaning up staged files: ${e.message}", e)
            }
        }
    }

    /**
     * Let the user pick a document. The picker is asynchronous: this returns a
     * success map immediately and the chosen file arrives later as a
     * `StudyLink\Documents\Events\DocumentPicked` event.
     *
     * Parameters:
     *   - types: array of extension strings, e.g. ["pdf", "jpg"] (default ["pdf"])
     *   - directory: string - Absolute destination directory the pick is copied
     *     into (required; PHP passes down a path inside the app's own storage)
     *
     * Returns:
     *   - success: boolean
     * Error map (mobile-share style):
     *   - error: string
     */
    class Pick(private val activity: FragmentActivity) : BridgeFunction {
        override fun execute(parameters: Map<String, Any>): Map<String, Any> {
            val directory = parameters["directory"] as? String
            if (directory.isNullOrEmpty()) {
                Log.e(TAG, "directory parameter is required")
                return mapOf("error" to "directory parameter is required")
            }

            val extensions = (parameters["types"] as? List<*>)
                ?.filterIsInstance<String>()
                ?.takeIf { it.isNotEmpty() }
                ?: listOf("pdf")

            val mimeTypes = extensions
                .map { mimeTypeForExtension(it) }
                .distinct()
                .toTypedArray()

            Log.d(TAG, "Pick requested - types: $extensions, mimes: ${mimeTypes.joinToString()}, dir: $directory")

            // Fragment install and launch must happen on the main thread. The
            // headless fragment is installed the same way NativeActionCoordinator
            // installs itself (find-by-tag, else add + commitNow); commitNow runs
            // the transaction synchronously so registerForActivityResult (a field
            // initialiser) has already registered before we launch.
            Handler(Looper.getMainLooper()).post {
                try {
                    val fragment = installPickerFragment(activity)
                    fragment.launch(directory, mimeTypes)
                } catch (e: Exception) {
                    Log.e(TAG, "Error launching picker: ${e.message}", e)
                    dispatchPickerFailure(activity, e.message ?: "Unknown error")
                }
            }

            return mapOf("success" to true)
        }

        private fun installPickerFragment(activity: FragmentActivity): DocumentsPickerFragment {
            val existing = activity.supportFragmentManager
                .findFragmentByTag(PICKER_FRAGMENT_TAG) as? DocumentsPickerFragment
            if (existing != null) return existing

            return DocumentsPickerFragment().also { fragment ->
                activity.supportFragmentManager.beginTransaction()
                    .add(fragment, PICKER_FRAGMENT_TAG)
                    .commitNow()
            }
        }

        private fun mimeTypeForExtension(extension: String): String {
            val ext = extension.trim().removePrefix(".").lowercase()
            return when (ext) {
                "pdf" -> "application/pdf"
                "jpg", "jpeg" -> "image/jpeg"
                "png" -> "image/png"
                else -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "*/*"
            }
        }
    }

    /**
     * Headless fragment that owns the OpenDocument contract. Its launcher is
     * registered as a field initialiser (before STARTED), which is why the
     * launching Pick call installs it via commitNow and uses it immediately.
     */
    class DocumentsPickerFragment : Fragment() {

        private var destinationDir: String? = null

        private val picker =
            registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
                handleResult(uri)
            }

        /**
         * The destination survives process death: Android may kill the app
         * while the system picker is in the foreground, recreate this fragment,
         * and only then deliver the result — a plain field would be null by
         * the time handleResult ran.
         */
        override fun onCreate(savedInstanceState: Bundle?) {
            super.onCreate(savedInstanceState)
            destinationDir = savedInstanceState?.getString(STATE_DESTINATION_DIR) ?: destinationDir
        }

        override fun onSaveInstanceState(outState: Bundle) {
            super.onSaveInstanceState(outState)
            outState.putString(STATE_DESTINATION_DIR, destinationDir)
        }

        fun launch(directory: String, mimeTypes: Array<String>) {
            destinationDir = directory
            picker.launch(if (mimeTypes.isEmpty()) arrayOf("*/*") else mimeTypes)
        }

        private fun handleResult(uri: Uri?) {
            val host = activity as? FragmentActivity ?: return

            if (uri == null) {
                Log.d(TAG, "Picker cancelled")
                val payload = JSONObject().apply {
                    put("success", false)
                    put("cancelled", true)
                }
                dispatch(host, payload)
                return
            }

            val dir = destinationDir
            if (dir == null) {
                Log.e(TAG, "No destination directory set")
                dispatch(host, JSONObject().apply {
                    put("success", false)
                    put("error", "No destination directory set")
                })
                return
            }

            // DISPLAY_NAME comes from the document provider and is untrusted:
            // a hostile provider can put path separators in it to escape the
            // destination directory, so only the basename survives.
            val displayName = sanitizeFileName(queryDisplayName(uri) ?: "document")
            val resolver = host.applicationContext.contentResolver

            // The picked document can be large — or streamed on demand by a
            // cloud provider — so the copy runs off the main thread; blocking
            // here would ANR the app on a slow download.
            Thread {
                try {
                    val mime = resolver.getType(uri) ?: "application/octet-stream"

                    val destDir = File(dir)
                    destDir.mkdirs()

                    val target = uniqueFile(destDir, displayName)
                    resolver.openInputStream(uri)?.use { input ->
                        target.outputStream().use { output ->
                            input.copyTo(output)
                        }
                    } ?: throw IllegalStateException("Could not open the picked document")

                    Log.d(TAG, "Picked document copied to: ${target.absolutePath}")

                    val fileEntry = JSONObject().apply {
                        put("path", target.absolutePath)
                        put("name", displayName)
                        put("mime", mime)
                    }
                    val payload = JSONObject().apply {
                        put("success", true)
                        put("count", 1)
                        put("cancelled", false)
                        put("files", JSONArray().put(fileEntry))
                    }
                    dispatch(host, payload)
                } catch (e: Exception) {
                    Log.e(TAG, "Error handling picked document: ${e.message}", e)
                    val payload = JSONObject().apply {
                        put("success", false)
                        put("error", e.message ?: "Unknown error")
                    }
                    dispatch(host, payload)
                }
            }.start()
        }

        /** Resolve the human-readable name of the picked document. */
        private fun queryDisplayName(uri: Uri): String? {
            return try {
                requireContext().contentResolver.query(
                    uri,
                    arrayOf(OpenableColumns.DISPLAY_NAME),
                    null,
                    null,
                    null
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (idx >= 0 && !cursor.isNull(idx)) cursor.getString(idx) else null
                    } else {
                        null
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error querying display name: ${e.message}", e)
                null
            }
        }

        /** Dispatch on the main thread — the copy above finishes on a worker. */
        private fun dispatch(host: FragmentActivity, payload: JSONObject) {
            Handler(Looper.getMainLooper()).post {
                NativeActionCoordinator.dispatchEvent(
                    host,
                    DOCUMENT_PICKED_EVENT,
                    payload.toString()
                )
            }
        }
    }

    // MARK: - Shared helpers

    /**
     * Reduce a provider-supplied display name to a safe basename. DISPLAY_NAME
     * is attacker-controllable, so anything before a path separator is dropped
     * and a name that reduces to nothing (or a dot-segment) falls back to
     * "document".
     */
    private fun sanitizeFileName(name: String): String {
        val basename = name.substringAfterLast('/').substringAfterLast('\\').trim()

        return if (basename.isEmpty() || basename == "." || basename == "..") "document" else basename
    }

    /** Infer a MIME type from a file extension, defaulting to octet-stream. */
    private fun inferMimeType(extension: String): String {
        if (extension.isEmpty()) return "application/octet-stream"
        return MimeTypeMap.getSingleton()
            .getMimeTypeFromExtension(extension.lowercase())
            ?: "application/octet-stream"
    }

    /**
     * Produce a file in [dir] named [name], suffixing "-1", "-2", ... before the
     * extension until the name is free, so a second pick of "syllabus.pdf" lands
     * on "syllabus-1.pdf" rather than overwriting the first.
     */
    private fun uniqueFile(dir: File, name: String): File {
        val candidate = File(dir, name)
        if (!candidate.exists()) return candidate

        val dotIndex = name.lastIndexOf('.')
        val base = if (dotIndex > 0) name.substring(0, dotIndex) else name
        val extension = if (dotIndex > 0) name.substring(dotIndex) else ""

        var counter = 1
        while (true) {
            val next = File(dir, "$base-$counter$extension")
            if (!next.exists()) return next
            counter++
        }
    }

    /** Dispatch a failure event on the main thread from the Pick launch path. */
    private fun dispatchPickerFailure(activity: FragmentActivity, message: String) {
        val payload = JSONObject().apply {
            put("success", false)
            put("error", message)
        }
        NativeActionCoordinator.dispatchEvent(
            activity,
            DOCUMENT_PICKED_EVENT,
            payload.toString()
        )
    }
}
