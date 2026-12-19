package io.soundfi

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.text.InputType
import android.util.Log
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.random.Random

class MainActivity : Activity() {
    private val worker = Executors.newSingleThreadExecutor()
    @Volatile private var generation = 0
    private var pending: (() -> Unit)? = null
    private lateinit var column: LinearLayout
    private lateinit var mode: TextView
    private lateinit var status: TextView
    private lateinit var details: TextView
    private lateinit var web: WebView
    private lateinit var url: EditText
    private lateinit var action: Button
    private lateinit var search: Button
    private lateinit var hello: Button
    private lateinit var reliable: CheckBox
    private var router = false
    private var working = false
    private data class IncomingRequest(val type: Int, val id: Int, val fastest: Boolean, val body: ByteArray)

    override fun onCreate(bundle: Bundle?) {
        super.onCreate(bundle)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.statusBarColor = Color.rgb(24, 48, 44)
        column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val spacing = dp(18)
            setPadding(spacing, spacing, spacing, spacing)
            setBackgroundColor(Color.rgb(250, 249, 244))
        }
        setContentView(column)
        column.addView(label("SoundFi", 32))
        val modes = LinearLayout(this)
        modes.addView(button("Router") { showMode(true) })
        modes.addView(button("Client") { showMode(false) })
        column.addView(modes)
        mode = label("", 20)
        column.addView(mode)
        url = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT
            setSingleLine(true)
            hint = "Web address or search"
            imeOptions = EditorInfo.IME_ACTION_GO
            setText(Website.PHONECEL)
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_GO && !working) {
                    withMicrophone { startClient() }
                    true
                } else {
                    false
                }
            }
        }
        column.addView(url)
        action = button("") {
            if (working) stop()
            else if (router) withMicrophone(::startRouter)
            else withMicrophone { startClient(Wire.REQUEST) }
        }
        search = button("Search web") { withMicrophone { startClient(Wire.SEARCH) } }
        val actions = LinearLayout(this)
        actions.addView(action, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        actions.addView(search, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        column.addView(actions)
        hello = button("Test Hello World") { withMicrophone { startClient(Wire.HELLO) } }
        column.addView(hello)
        reliable = CheckBox(this).apply { text = "Slower audio mode" }
        column.addView(reliable)
        status = label("", 20)
        column.addView(status)
        details = label("", 15)
        column.addView(details)
        web = WebView(this).apply {
            settings.blockNetworkLoads = true
            settings.javaScriptEnabled = false
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true
                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest) =
                    WebResourceResponse("text/plain", "utf-8", null)
            }
        }
        column.addView(web, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        val startRouter = intent.getBooleanExtra("start_router", false)
        showMode(startRouter)
        if (startRouter) withMicrophone(::startRouter)
    }

    private fun showMode(useRouter: Boolean) {
        router = useRouter
        stop()
        mode.text = if (router) "Router mode" else "Client mode"
        val clientVisibility = if (router) android.view.View.GONE else android.view.View.VISIBLE
        url.visibility = clientVisibility
        hello.visibility = clientVisibility
        search.visibility = clientVisibility
        reliable.visibility = clientVisibility
        web.visibility = clientVisibility
        web.loadDataWithBaseURL(null, "", "text/html", "UTF-8", null)
    }

    private fun startRouter() = runTransfer { token, active ->
        var summary = ""
        while (active()) {
            publish(token, "Listening", summary)
            val request = receiveRequest(active) ?: break
            if (!active()) break
            val text = request.body.toString(Charsets.UTF_8)
            val reply: ByteArray
            if (request.type == Wire.HELLO) {
                if (text != "Hello World") continue
                summary = "Received Hello World"
                publish(token, "Hello World decoded", summary)
                reply = Wire.packagePage(Website.HELLO, text.toByteArray())
            } else {
                val searching = request.type == Wire.SEARCH
                publish(token, if (searching) "Searching the web" else "Fetching website", text)
                val result = if (searching) Website.search(text) else Website.fetch(text)
                val http = if (result.status > 0) "HTTP ${result.status}" else "No HTTP response"
                summary = "$text\n$http · ${result.internetBytes} internet bytes"
                reply = result.response
            }
            SystemClock.sleep(850)
            var sent = 0
            publish(token, "Transmitting", "$summary\n0 acoustic bytes sent")
            Modem.send(Wire.packets(Wire.REPLY, request.id, reply), request.fastest, active) { bytes ->
                sent += bytes
                publish(token, "Transmitting", "$summary\n$sent acoustic bytes sent")
            }
            summary += "\n$sent acoustic bytes sent"
        }
    }

    private fun receiveRequest(active: () -> Boolean): IncomingRequest? {
        var received: IncomingRequest? = null
        var first: Wire.Packet? = null
        var assembly: Wire.Assembly? = null
        var lastFrame = 0L
        Modem.listen(active) { packet, _, fastest ->
            if (packet.type == Wire.REPLY) return@listen false
            val now = SystemClock.elapsedRealtime()
            val previous = first
            val same = previous != null && packet.id == previous.id && packet.type == previous.type &&
                packet.total == previous.total && now - lastFrame < 12_000
            if (!same) {
                if (packet.index != 0) return@listen false
                first = packet
                assembly = Wire.Assembly(packet.total)
            }
            lastFrame = now
            val body = assembly?.add(packet) ?: return@listen false
            received = IncomingRequest(packet.type, packet.id, fastest, body)
            true
        }
        return received
    }

    private fun startClient(kind: Int? = null) {
        val input = url.text.toString().trim()
        if (kind != Wire.HELLO && input.contains("://") && !Uri.parse(input).userInfo.isNullOrEmpty()) {
            status.text = "Use an address without login credentials"
            details.text = ""
            return
        }
        val address = Website.parseAddress(input)
        val query = Website.searchQuery(input)
        val type = kind ?: if (address != null && query == input) Wire.REQUEST else Wire.SEARCH
        val request = when (type) {
            Wire.HELLO -> "Hello World"
            Wire.SEARCH -> query
            else -> address?.toString() ?: if (input.isEmpty()) Website.PHONECEL else {
                status.text = "Enter a public web address"
                details.text = ""
                return
            }
        }
        val limit = if (type == Wire.SEARCH) Wire.MAX_QUERY else Wire.MAX_MESSAGE
        if (request.toByteArray().size !in 1..limit) {
            status.text = "Enter up to $limit bytes"
            details.text = ""
            return
        }
        val fastest = !reliable.isChecked
        (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
            .hideSoftInputFromWindow(url.windowToken, 0)
        web.loadDataWithBaseURL(null, "", "text/html", "UTF-8", null)
        runTransfer { token, active ->
            val id = Random.nextInt(65536)
            publish(token, "Sending through speaker", request)
            Modem.send(Wire.packets(type, id, request.toByteArray()), fastest, active)
            if (!active()) return@runTransfer

            val waitStarted = SystemClock.elapsedRealtime()
            publish(token, "Listening for reply", "0 acoustic bytes received")
            var firstMarker = 0L
            var response: Wire.Assembly? = null
            var finished = false
            Modem.listen({ active() && SystemClock.elapsedRealtime() - waitStarted < 120_000 }) { packet, marker, _ ->
                if (packet.type != Wire.REPLY || packet.id != id) return@listen false
                if (firstMarker == 0L) firstMarker = if (marker > 0L) marker else waitStarted
                val transfer = response ?: Wire.Assembly(packet.total).also { response = it }
                val data = transfer.add(packet)
                val progress = "${transfer.bytes} acoustic bytes · ${transfer.count}/${packet.total} packets"
                if (data == null) {
                    publish(token, "Receiving reply", progress)
                    return@listen false
                }
                val seconds = (SystemClock.elapsedRealtime() - firstMarker).coerceAtLeast(1L) / 1000.0
                val speed = String.format(Locale.US, "%.1f B/s in %.2f s", data.size / seconds, seconds)
                val page = Wire.unpackPage(data)
                publish(token, if (page.kind == Website.ERROR) "Request failed" else "Reply received", "$progress\n$speed", Website.render(page))
                finished = true
                true
            }
            if (!finished && active()) publish(token, "Reply timed out", "Received ${response?.bytes ?: 0} bytes. Move the devices closer and try again.")
        }
    }

    private fun runTransfer(task: (Int, () -> Boolean) -> Unit) {
        val token = ++generation
        working = true
        updateButtons()
        worker.submit {
            try {
                task(token) { generation == token }
            } catch (failure: Exception) {
                publish(token, "Transfer stopped", failure.message.orEmpty())
            } finally {
                runOnUiThread {
                    if (generation == token) {
                        working = false
                        updateButtons()
                    }
                }
            }
        }
    }

    private fun publish(token: Int, message: String, explanation: String, html: String? = null) {
        if (generation != token) return
        Log.i("SoundFi", "$message · ${explanation.replace('\n', ' ')}")
        runOnUiThread {
            if (generation == token) {
                status.text = message
                details.text = explanation
                if (html != null) web.loadDataWithBaseURL(null, html, "text/html", "UTF-8", null)
            }
        }
    }

    private fun stop() {
        generation++
        working = false
        status.text = "Ready"
        details.text = ""
        updateButtons()
    }

    private fun updateButtons() {
        action.text = if (working) "Stop" else if (router) "Start Router" else "Open page"
        hello.isEnabled = !working
        search.isEnabled = !working
        url.isEnabled = !working
        reliable.isEnabled = !working
    }

    private fun withMicrophone(task: () -> Unit) {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) task()
        else {
            pending = task
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1)
        }
    }

    override fun onRequestPermissionsResult(request: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(request, permissions, results)
        if (request == 1) {
            if (results.firstOrNull() == PackageManager.PERMISSION_GRANTED) pending?.invoke()
            else status.text = "Microphone permission is needed."
            pending = null
        }
    }

    override fun onStop() {
        super.onStop()
        if (working) stop()
    }

    override fun onDestroy() {
        worker.shutdown()
        web.destroy()
        super.onDestroy()
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    private fun button(title: String, clicked: () -> Unit) = Button(this).apply {
        text = title
        isAllCaps = false
        setOnClickListener { clicked() }
    }

    private fun label(title: String, size: Int) = TextView(this).apply {
        text = title
        textSize = size.toFloat()
        setTextColor(Color.rgb(24, 48, 44))
        setPadding(0, dp(5), 0, dp(5))
    }
}
