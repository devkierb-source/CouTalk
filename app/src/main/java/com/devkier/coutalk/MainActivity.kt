package com.devkier.coutalk

import android.app.AlertDialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.util.Base64
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.*
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.*

data class ChatMessage(
    val id: String,
    val sender: String,
    val text: String,
    val imageBase64: String,
    val timestamp: Long
)

class MainActivity : AppCompatActivity() {

    private val firebaseBaseUrl = "https://couple-chat-3cd39-default-rtdb.asia-southeast1.firebasedatabase.app"
    private var currentUser = "Kier"
    private var roomCode = ""
    private val messages = mutableListOf<ChatMessage>()
    private lateinit var adapter: ChatAdapter
    private lateinit var rvMessages: RecyclerView
    private var pollingJob: Job? = null
    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())

    private val pickImageLauncher = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        uri?.let { sendPhotoMessage(it) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        val layoutLogin = findViewById<LinearLayout>(R.id.layoutLogin)
        val layoutChat = findViewById<LinearLayout>(R.id.layoutChat)
        val rbKier = findViewById<RadioButton>(R.id.rbKier)
        val rbKim = findViewById<RadioButton>(R.id.rbKim)
        val etPasscode = findViewById<EditText>(R.id.etPasscode)
        val btnEnter = findViewById<Button>(R.id.btnEnter)
        val btnLock = findViewById<Button>(R.id.btnLock)
        val btnPickPhoto = findViewById<ImageButton>(R.id.btnPickPhoto)
        val etMessage = findViewById<EditText>(R.id.etMessage)
        val btnSend = findViewById<Button>(R.id.btnSend)
        val tvSubtitle = findViewById<TextView>(R.id.tvSubtitle)

        rvMessages = findViewById(R.id.rvMessages)
        adapter = ChatAdapter(messages)
        rvMessages.layoutManager = LinearLayoutManager(this).apply { stackFromEnd = true }
        rvMessages.adapter = adapter

        val prefs = getSharedPreferences("coutalk_prefs", Context.MODE_PRIVATE)
        val savedUser = prefs.getString("user", "Kier") ?: "Kier"
        val savedPass = prefs.getString("passcode", "") ?: ""
        if (savedUser == "Kim") rbKim.isChecked = true else rbKier.isChecked = true
        etPasscode.setText(savedPass)

        btnEnter.setOnClickListener {
            val code = etPasscode.text.toString().trim()
            if (code.length < 4) {
                Toast.makeText(this, "Maglagay ng secret passcode ^(min 4 chars^)", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            currentUser = if (rbKim.isChecked) "Kim" else "Kier"
            roomCode = code.replace("[^a-zA-Z0-9_-]".toRegex(), "_")

            prefs.edit().putString("user", currentUser).putString("passcode", code).apply()
            tvSubtitle.text = "Logged in as $currentUser • Saved in Cloud"
            layoutLogin.visibility = View.GONE
            layoutChat.visibility = View.VISIBLE
            startSyncLoop()
        }

        btnLock.setOnClickListener {
            pollingJob?.cancel()
            layoutChat.visibility = View.GONE
            layoutLogin.visibility = View.VISIBLE
        }

        btnPickPhoto.setOnClickListener {
            pickImageLauncher.launch("image/*")
        }

        btnSend.setOnClickListener {
            val text = etMessage.text.toString().trim()
            if (text.isNotEmpty()) {
                etMessage.setText("")
                pushMessage(text, "")
            }
        }
    }

    private fun sendPhotoMessage(uri: Uri) {
        Toast.makeText(this, "Sending photo...", Toast.LENGTH_SHORT).show()
        scope.launch(Dispatchers.IO) {
            try {
                val inputStream = contentResolver.openInputStream(uri)
                val original = BitmapFactory.decodeStream(inputStream)
                inputStream?.close()
                if (original != null) {
                    val maxDim = 640
                    val ratio = Math.min(maxDim.toFloat() / original.width, maxDim.toFloat() / original.height)
                    val w = if (ratio < 1f) (original.width * ratio).toInt() else original.width
                    val h = if (ratio < 1f) (original.height * ratio).toInt() else original.height
                    val scaled = Bitmap.createScaledBitmap(original, w, h, true)
                    val baos = ByteArrayOutputStream()
                    scaled.compress(Bitmap.CompressFormat.JPEG, 70, baos)
                    val b64 = Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
                    withContext(Dispatchers.Main) {
                        pushMessage("", b64)
                    }
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@MainActivity, "Failed to load image", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun pushMessage(text: String, imageBase64: String) {
        scope.launch(Dispatchers.IO) {
            try {
                val url = URL("$firebaseBaseUrl/rooms/$roomCode/messages.json")
                val conn = url.openConnection() as HttpURLConnection
                conn.requestMethod = "POST"
                conn.setRequestProperty("Content-Type", "application/json")
                conn.doOutput = true

                val json = JSONObject().apply {
                    put("sender", currentUser)
                    put("text", text)
                    put("imageBase64", imageBase64)
                    put("timestamp", System.currentTimeMillis())
                }
                conn.outputStream.use { it.write(json.toString().toByteArray()) }
                conn.responseCode
                conn.disconnect()
                fetchMessages()
            } catch (_: Exception) {
            }
        }
    }

    private fun startSyncLoop() {
        pollingJob?.cancel()
        pollingJob = scope.launch(Dispatchers.IO) {
            while (isActive) {
                fetchMessages()
                delay(2500)
            }
        }
    }

    private suspend fun fetchMessages() {
        try {
            val url = URL("$firebaseBaseUrl/rooms/$roomCode/messages.json")
            val conn = url.openConnection() as HttpURLConnection
            conn.requestMethod = "GET"
            conn.connectTimeout = 8000
            conn.readTimeout = 8000
            if (conn.responseCode == 200) {
                val raw = conn.inputStream.bufferedReader().use { it.readText() }
                if (raw != "null" && raw.startsWith("{")) {
                    val root = JSONObject(raw)
                    val loaded = mutableListOf<ChatMessage>()
                    val keys = root.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        val obj = root.getJSONObject(k)
                        loaded.add(
                            ChatMessage(
                                id = k,
                                sender = obj.optString("sender", "Kier"),
                                text = obj.optString("text", ""),
                                imageBase64 = obj.optString("imageBase64", ""),
                                timestamp = obj.optLong("timestamp", 0L)
                            )
                        )
                    }
                    loaded.sortBy { it.timestamp }
                    withContext(Dispatchers.Main) {
                        if (loaded.size != messages.size) {
                            messages.clear()
                            messages.addAll(loaded)
                            adapter.notifyDataSetChanged()
                            if (messages.isNotEmpty()) {
                                rvMessages.scrollToPosition(messages.size - 1)
                            }
                        }
                    }
                }
            }
            conn.disconnect()
        } catch (_: Exception) {
        }
    }

    override fun onDestroy() {
        pollingJob?.cancel()
        scope.cancel()
        super.onDestroy()
    }

    inner class ChatAdapter(private val items: List<ChatMessage>) :
        RecyclerView.Adapter<ChatAdapter.MsgViewHolder>() {

        inner class MsgViewHolder(view: View) : RecyclerView.ViewHolder(view) {
            val container: LinearLayout = view.findViewById(R.id.bubbleContainer)
            val box: LinearLayout = view.findViewById(R.id.bubbleBox)
            val tvSender: TextView = view.findViewById(R.id.tvSender)
            val ivPhoto: ImageView = view.findViewById(R.id.ivPhoto)
            val tvText: TextView = view.findViewById(R.id.tvText)
            val tvTime: TextView = view.findViewById(R.id.tvTime)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): MsgViewHolder {
            val v = LayoutInflater.from(parent.context).inflate(R.layout.item_message, parent, false)
            return MsgViewHolder(v)
        }

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: MsgViewHolder, position: Int) {
            val msg = items[position]
            val isMe = msg.sender == currentUser

            holder.container.gravity = if (isMe) Gravity.END else Gravity.START
            holder.box.setBackgroundColor(
                if (isMe) Color.parseColor("#5C2D42") else Color.parseColor("#2B1E26")
            )
            holder.tvSender.text = msg.sender

            if (msg.text.isNotEmpty()) {
                holder.tvText.visibility = View.VISIBLE
                holder.tvText.text = msg.text
            } else {
                holder.tvText.visibility = View.GONE
            }

            if (msg.imageBase64.isNotEmpty()) {
                holder.ivPhoto.visibility = View.VISIBLE
                try {
                    val bytes = Base64.decode(msg.imageBase64, Base64.DEFAULT)
                    val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                    holder.ivPhoto.setImageBitmap(bmp)
                    holder.ivPhoto.setOnClickListener {
                        val fullView = ImageView(this@MainActivity).apply {
                            setImageBitmap(bmp)
                            adjustViewBounds = true
                        }
                        AlertDialog.Builder(this@MainActivity)
                            .setView(fullView)
                            .setPositiveButton("Close", null)
                            .show()
                    }
                } catch (_: Exception) {
                    holder.ivPhoto.visibility = View.GONE
                }
            } else {
                holder.ivPhoto.visibility = View.GONE
            }

            val sdf = SimpleDateFormat("hh:mm a", Locale.getDefault())
            holder.tvTime.text = sdf.format(Date(msg.timestamp))
        }
    }
}
