package com.example.deviceflasher

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Bundle
import android.webkit.*
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import java.net.HttpURLConnection
import java.net.URL

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private lateinit var statusText: TextView
    private lateinit var btnLoad: Button
    private lateinit var btnFlash: Button
    
    private var provisioningData: ProvisioningData? = null

    private val pickFileLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        uri?.let { loadAndDecryptFile(it) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        webView = findViewById(R.id.webView)
        statusText = findViewById(R.id.statusText)
        btnLoad = findViewById(R.id.btnLoad)
        btnFlash = findViewById(R.id.btnFlash)

        setupWebView()

        btnLoad.setOnClickListener { pickFileLauncher.launch("*/*") }
        btnFlash.setOnClickListener { startFlashingProcess() }
    }

    private fun loadAndDecryptFile(uri: Uri) {
        try {
            val inputStream = contentResolver.openInputStream(uri)
            val encryptedBytes = inputStream?.readBytes() ?: throw Exception("Empty file")
            inputStream.close()

            provisioningData = ProvisioningManager.decryptAndParse(encryptedBytes)
            val data = provisioningData!!
            MemoryFileProvider.firmwareBytes = data.firmware
            
            statusText.text = "Loaded: Serial ${data.serial}\nFirmware: ${data.firmwareVersion}\nReady to Flash."
            Toast.makeText(this, "File Decrypted Successfully", Toast.LENGTH_SHORT).show()
            btnFlash.isEnabled = true
        } catch (e: SecurityException) {
            statusText.text = "Error: ${e.message}"
            Toast.makeText(this, "Rejected: Corrupt or tampered file", Toast.LENGTH_LONG).show()
            btnFlash.isEnabled = false
        } catch (e: Exception) {
            statusText.text = "Error loading file."
            btnFlash.isEnabled = false
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        webView.settings.javaScriptEnabled = true
        webView.settings.domStorageEnabled = true
        
        webView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                if (url != null && url.contains("10.0.1.1")) {
                    checkDeviceIdAndPreparePage()
                }
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            // Intercept file selection to serve from RAM (Zero disk writes)
            override fun onShowFileChooser(
                webView: WebView, callback: ValueCallback<Array<Uri>>,
                fileChooserParams: FileChooserParams
            ): Boolean {
                val uri = Uri.parse("content://${packageName}.memoryprovider/firmware.bin")
                callback.onReceiveValue(arrayOf(uri))
                return true
            }
        }

        // JS Interface to catch flash results and verify Device ID
        webView.addJavascriptInterface(object {
            @JavascriptInterface
            fun onFlashResult(success: Boolean, errorText: String) {
                runOnUiThread {
                    if (success) {
                        statusText.text = "Success: Firmware Flashed!"
                    } else {
                        statusText.text = "Failed: $errorText"
                    }
                    clearSecureMemory()
                }
            }

            @JavascriptInterface
            fun verifyIdCallback(actualId: String) {
                runOnUiThread {
                    val expectedId = provisioningData?.serial
                    if (actualId.trim() == expectedId) {
                        injectTokenAndFile()
                    } else {
                        statusText.text = "Blocked: Device ID Mismatch!\nExpected: $expectedId\nActual: $actualId"
                        clearSecureMemory()
                    }
                }
            }
        }, "AndroidApp")
    }

    private fun startFlashingProcess() {
        if (provisioningData == null) {
            Toast.makeText(this, "Load a provisioning file first", Toast.LENGTH_SHORT).show()
            return
        }

        if (!isConnectedToDeviceAP()) {
            statusText.text = "Error: Connect to Device Wi-Fi (10.0.1.1) first."
            return
        }

        statusText.text = "Connecting to device admin page..."
        webView.loadUrl("http://10.0.1.1/secure.html")
    }

    private fun checkDeviceIdAndPreparePage() {
        // Req 3: Check Device ID match before flashing
        val jsCheck = """
            (function() {
                // TODO: Change 'deviceId' to the actual HTML ID of the serial number on your admin page
                var deviceIdElement = document.getElementById('deviceId'); 
                if (deviceIdElement) {
                    AndroidApp.verifyIdCallback(deviceIdElement.innerText.trim());
                } else {
                    AndroidApp.verifyIdCallback('NOT_FOUND');
                }
            })();
        """.trimIndent()
        webView.evaluateJavascript(jsCheck, null)
    }

    private fun injectTokenAndFile() {
        val data = provisioningData ?: return
        statusText.text = "Injecting credentials and firmware..."
        
        val jsInject = """
            (function() {
                // TODO: Adjust these selectors to match your actual HTML structure
                document.getElementById('token').value = '${data.token}';
                
                var firmwareTab = document.querySelector('a[href="#firmware"]') || document.getElementById('firmwareTab');
                if(firmwareTab) firmwareTab.click();
                
                var imageType = document.getElementById('imageType');
                if(imageType) imageType.value = 'firmware';
                
                // Trigger file input to use our MemoryFileProvider
                var fileInput = document.getElementById('fileInput') || document.querySelector('input[type="file"]');
                if(fileInput) fileInput.click(); 
            })();
        """.trimIndent()
        
        webView.evaluateJavascript(jsInject, null)
        statusText.text = "Ready. Click 'Flash Image' on the web page."
    }

    private fun clearSecureMemory() {
        // Req Security 2: Clear token and firmware from memory
        provisioningData?.wipe()
        provisioningData = null
        MemoryFileProvider.firmwareBytes = null
        System.gc() 
    }

    private fun isConnectedToDeviceAP(): Boolean {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = cm.activeNetwork ?: return false
        val capabilities = cm.getNetworkCapabilities(network) ?: return false
        
        if (!capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return false

        // Req 4: Check if 10.0.1.1 is actually reachable
        return try {
            val url = URL("http://10.0.1.1")
            val connection = url.openConnection() as HttpURLConnection
            connection.connectTimeout = 2000
            connection.requestMethod = "HEAD"
            val code = connection.responseCode
            connection.disconnect()
            code in 200..399
        } catch (e: Exception) {
            false
        }
    }
    
    override fun onDestroy() {
        super.onDestroy()
        clearSecureMemory()
    }
}