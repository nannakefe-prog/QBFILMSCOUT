package com.qbfilmscout

import android.app.Activity
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.print.PrintAttributes
import android.print.PrintManager
import android.provider.MediaStore
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import java.io.File
import java.nio.charset.StandardCharsets

class ScoutDatabase(context: Context) : SQLiteOpenHelper(context, "qb_film_scout.db", null, 1) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE app_state (id INTEGER PRIMARY KEY CHECK(id = 1), state_json TEXT NOT NULL, updated_at INTEGER NOT NULL)"
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    @Synchronized
    fun readState(): String? {
        readableDatabase.rawQuery("SELECT state_json FROM app_state WHERE id = 1", null).use { cursor ->
            return if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    }

    @Synchronized
    fun writeState(json: String) {
        val values = ContentValues().apply {
            put("id", 1)
            put("state_json", json)
            put("updated_at", System.currentTimeMillis())
        }
        writableDatabase.insertWithOnConflict("app_state", null, values, SQLiteDatabase.CONFLICT_REPLACE)
    }
}

class MainActivity : Activity() {
    private lateinit var webView: WebView
    private lateinit var database: ScoutDatabase
    private var fileChooserCallback: ValueCallback<Array<Uri>>? = null
    private val fileChooserRequest = 4711
    private val mainHandler = Handler(Looper.getMainLooper())
    private var printWebView: WebView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.rgb(11, 18, 32)
        window.navigationBarColor = Color.rgb(11, 18, 32)
        database = ScoutDatabase(this)

        webView = WebView(this)
        webView.setBackgroundColor(Color.rgb(11, 18, 32))
        webView.settings.javaScriptEnabled = true
        webView.settings.domStorageEnabled = true
        webView.settings.allowFileAccess = true
        webView.settings.allowContentAccess = true
        webView.settings.javaScriptCanOpenWindowsAutomatically = false
        webView.addJavascriptInterface(AndroidStorageBridge(), "AndroidStorage")
        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                // Keep the scouting UI inside the app. It does not require external navigation.
                return request?.url?.scheme !in listOf("file", "about", "data")
            }
        }
        webView.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(
                view: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>?,
                fileChooserParams: FileChooserParams?
            ): Boolean {
                this@MainActivity.fileChooserCallback?.onReceiveValue(null)
                this@MainActivity.fileChooserCallback = filePathCallback
                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "*/*"
                    putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/json", "text/json", "text/plain"))
                }
                return try {
                    startActivityForResult(intent, fileChooserRequest)
                    true
                } catch (_: Exception) {
                    this@MainActivity.fileChooserCallback?.onReceiveValue(null)
                    this@MainActivity.fileChooserCallback = null
                    false
                }
            }
        }
        setContentView(webView)
        webView.loadUrl("file:///android_asset/index.html")
    }

    @Deprecated("Android WebView file picker callback")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == fileChooserRequest) {
            val result = if (resultCode == RESULT_OK) data?.data?.let { arrayOf(it) } else null
            fileChooserCallback?.onReceiveValue(result)
            fileChooserCallback = null
        }
    }

    inner class AndroidStorageBridge {
        @JavascriptInterface
        fun loadState(): String {
            return try {
                database.readState() ?: readAutoBackup().also { recovered ->
                    if (!recovered.isNullOrBlank()) database.writeState(recovered)
                } ?: ""
            } catch (_: Exception) {
                ""
            }
        }

        @JavascriptInterface
        fun saveState(json: String): String {
            return try {
                database.writeState(json)
                if (writeAutoBackup(json)) "OK" else "DB_ONLY"
            } catch (_: Exception) {
                "ERROR"
            }
        }

        @JavascriptInterface
        fun saveDownload(fileName: String, mimeType: String, contents: String): String {
            return try {
                writeDownload(fileName, mimeType, contents)
                "OK"
            } catch (_: Exception) {
                "ERROR"
            }
        }

        @JavascriptInterface
        fun printHtml(title: String, html: String) {
            mainHandler.post { printReport(title, html) }
        }
    }

    private fun writeAutoBackup(json: String): Boolean {
        val prefs = getSharedPreferences("qb_scout_storage", MODE_PRIVATE)
        val savedUriText = prefs.getString("auto_backup_uri", null)
        if (!savedUriText.isNullOrBlank()) {
            try {
                contentResolver.openOutputStream(Uri.parse(savedUriText), "wt")?.use {
                    it.write(json.toByteArray(StandardCharsets.UTF_8))
                } ?: throw IllegalStateException("Could not open backup")
                return true
            } catch (_: Exception) {
                prefs.edit().remove("auto_backup_uri").apply()
            }
        }

        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "QB_Film_Scout_AutoBackup.json")
            put(MediaStore.MediaColumns.MIME_TYPE, "application/json")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/QB Film Scout")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return false
        return try {
            contentResolver.openOutputStream(uri)?.use {
                it.write(json.toByteArray(StandardCharsets.UTF_8))
            } ?: throw IllegalStateException("Could not create backup file")
            contentResolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            prefs.edit().putString("auto_backup_uri", uri.toString()).apply()
            true
        } catch (_: Exception) {
            contentResolver.delete(uri, null, null)
            false
        }
    }

    private fun readAutoBackup(): String? {
        val prefs = getSharedPreferences("qb_scout_storage", MODE_PRIVATE)
        val uriText = prefs.getString("auto_backup_uri", null)
        if (!uriText.isNullOrBlank()) {
            try {
                return contentResolver.openInputStream(Uri.parse(uriText))?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() }
            } catch (_: Exception) {
                prefs.edit().remove("auto_backup_uri").apply()
            }
        }
        val projection = arrayOf(MediaStore.MediaColumns._ID)
        val selection = "${MediaStore.MediaColumns.DISPLAY_NAME}=? AND ${MediaStore.MediaColumns.RELATIVE_PATH}=?"
        val args = arrayOf("QB_Film_Scout_AutoBackup.json", "${Environment.DIRECTORY_DOWNLOADS}/QB Film Scout/")
        contentResolver.query(MediaStore.Downloads.EXTERNAL_CONTENT_URI, projection, selection, args, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val uri = ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cursor.getLong(0))
                prefs.edit().putString("auto_backup_uri", uri.toString()).apply()
                return contentResolver.openInputStream(uri)?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() }
            }
        }
        return null
    }

    private fun writeDownload(fileName: String, mimeType: String, contents: String) {
        val safeName = File(fileName).name.ifBlank { "QB_Film_Scout_Export.txt" }
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, safeName)
            put(MediaStore.MediaColumns.MIME_TYPE, mimeType.ifBlank { "application/octet-stream" })
            put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/QB Film Scout")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IllegalStateException("Could not create export file")
        try {
            contentResolver.openOutputStream(uri)?.use { it.write(contents.toByteArray(StandardCharsets.UTF_8)) }
                ?: throw IllegalStateException("Could not write export")
            contentResolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) {
            contentResolver.delete(uri, null, null)
            throw e
        }
    }

    private fun printReport(title: String, html: String) {
        val printer = getSystemService(Context.PRINT_SERVICE) as PrintManager
        val reportView = WebView(this)
        reportView.settings.javaScriptEnabled = false
        reportView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                val adapter = reportView.createPrintDocumentAdapter(title)
                printer.print(
                    title,
                    adapter,
                    PrintAttributes.Builder().setMediaSize(PrintAttributes.MediaSize.ISO_A4).build()
                )
            }
        }
        printWebView = reportView
        reportView.loadDataWithBaseURL(null, html, "text/html", "UTF-8", null)
    }

    override fun onBackPressed() {
        if (::webView.isInitialized) {
            webView.evaluateJavascript("document.activeElement && document.activeElement.blur()", null)
        }
        super.onBackPressed()
    }

    override fun onDestroy() {
        if (::webView.isInitialized) {
            webView.removeJavascriptInterface("AndroidStorage")
            webView.destroy()
        }
        database.close()
        super.onDestroy()
    }
}
