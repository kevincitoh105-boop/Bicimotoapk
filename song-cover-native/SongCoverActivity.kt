package com.voicestudio.phone

import android.Manifest
import android.app.Activity
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.StatFs
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.view.View
import android.view.WindowManager
import android.widget.*
import java.io.*
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.Locale
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlin.math.max

/** Fully local: Demucs separates the song, Seed-VC changes the singing voice, then the stems are remixed. */
class SongCoverActivity : Activity() {
    private val ui = Handler(Looper.getMainLooper())
    private val folder by lazy { File(getExternalFilesDir(null) ?: filesDir, "song-cover").apply { mkdirs() } }
    private val models by lazy { File(folder, "models").apply { mkdirs() } }
    private val referenceFile by lazy { File(folder, "my_voice_reference.wav") }
    private val demucsFile by lazy { File(models, "htdemucs_6s.safetensors") }
    private val seedFile by lazy { File(models, "seed-vc-mlx-q8_0.gguf") }
    private lateinit var voiceInfo: TextView
    private lateinit var songInfo: TextView
    private lateinit var status: TextView
    private lateinit var progress: ProgressBar
    private lateinit var recordButton: Button
    private lateinit var makeButton: Button
    private var recorder: Recorder? = null
    private var voice = FloatArray(0)
    private var song: Uri? = null
    private var songTitle = ""
    @Volatile private var running = false

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        buildPage()
        if (referenceFile.isFile) thread {
            try {
                val saved = AudioIo.readWav(referenceFile)
                ui.post { voice = saved; voiceInfo.text = "Muestra guardada (" + secs(saved.size) + " s)"; updateButtons() }
            } catch (_: Throwable) { referenceFile.delete() }
        }
    }

    override fun onDestroy() {
        recorder?.let { try { it.stop() } catch (_: Throwable) {} }
        super.onDestroy()
    }

    private fun buildPage() {
        val scroll = ScrollView(this)
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(18), dp(18), dp(28))
            setBackgroundColor(getColor(R.color.bg))
        }
        scroll.addView(page); setContentView(scroll)
        page.addView(TextView(this).apply {
            text = "Mi voz en mis canciones"; textSize = 24f
            setTypeface(typeface, android.graphics.Typeface.BOLD); setTextColor(getColor(R.color.text))
        })
        page.addView(TextView(this).apply {
            text = "Graba tu voz, escoge una canción y crea una versión con tu timbre. El audio se procesa en este teléfono."
            textSize = 14f; setTextColor(getColor(R.color.muted)); setPadding(0, dp(6), 0, dp(14))
        })
        addCard(page, "1. Tu voz") {
            addView(TextView(this@SongCoverActivity).apply {
                text = "Graba entre 10 y 30 segundos cantando solo, sin música de fondo. También puedes importar una grabación."
                textSize = 13f; setTextColor(getColor(R.color.muted))
            })
            voiceInfo = TextView(this@SongCoverActivity).apply {
                text = "Todavía no hay una muestra de tu voz."; textSize = 13f
                setTextColor(getColor(R.color.text)); setPadding(0, dp(8), 0, dp(8))
            }
            addView(voiceInfo)
            recordButton = actionButton("Grabar mi voz") { toggleRecord() }; addView(recordButton)
            addView(actionButton("Importar grabación") { pick(PICK_VOICE) })
        }
        addCard(page, "2. La canción") {
            addView(TextView(this@SongCoverActivity).apply {
                text = "Escoge un MP3, M4A, WAV u otro audio que Android pueda abrir."
                textSize = 13f; setTextColor(getColor(R.color.muted))
            })
            songInfo = TextView(this@SongCoverActivity).apply {
                text = "Ninguna canción seleccionada."; textSize = 13f
                setTextColor(getColor(R.color.text)); setPadding(0, dp(8), 0, dp(8))
            }
            addView(songInfo)
            addView(actionButton("Elegir canción") { pick(PICK_SONG) })
        }
        addCard(page, "3. Crear la versión") {
            addView(TextView(this@SongCoverActivity).apply {
                text = "La primera instalación descarga los modelos (aprox. 3,2 GB). Después puedes convertir sin conexión. Se recomiendan 8 GB de RAM y al menos 4 GB libres; en móviles con menos memoria el proceso puede tardar o cerrarse."
                textSize = 13f; setTextColor(getColor(R.color.muted))
            })
            progress = ProgressBar(this@SongCoverActivity, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 1000; progress = 0; visibility = View.GONE
            }
            addView(progress)
            status = TextView(this@SongCoverActivity).apply {
                text = "Necesita espacio libre y bastante memoria."; textSize = 13f
                setTextColor(getColor(R.color.muted)); setPadding(0, dp(8), 0, dp(8))
            }
            addView(status)
            makeButton = actionButton("Poner mi voz en la canción") { makeCover() }; addView(makeButton)
        }
        page.addView(TextView(this).apply {
            text = "Seed-VC conserva la melodía original y cambia el timbre. El resultado depende de la grabación y la potencia del teléfono. Usa voces propias o con permiso."
            textSize = 12f; setTextColor(getColor(R.color.muted)); setPadding(0, dp(8), 0, dp(12))
        })
        page.addView(actionButton("Volver") { finish() })
        updateButtons()
    }

    private fun addCard(page: LinearLayout, title: String, fill: LinearLayout.() -> Unit) {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(14), dp(14), dp(14))
            setBackgroundResource(R.drawable.card)
        }
        card.addView(TextView(this).apply {
            text = title; textSize = 16f; setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(getColor(R.color.text)); setPadding(0, 0, 0, dp(8))
        })
        card.fill()
        page.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) })
    }

    private fun actionButton(label: String, action: () -> Unit) = Button(this).apply {
        text = label; isAllCaps = false; textSize = 14f
        setTextColor(getColor(android.R.color.white)); setBackgroundResource(R.drawable.btn_primary)
        stateListAnimator = null; setOnClickListener { action() }
    }

    private fun updateButtons() {
        if (!::makeButton.isInitialized) return
        makeButton.isEnabled = !running && voice.size >= Rvc.SR * 5 && song != null
        recordButton.isEnabled = !running
    }

    private fun pick(request: Int) {
        if (running) return
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE); type = "audio/*"
        }, request)
    }

    @Deprecated("Legacy picker callback retained for app compatibility.")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        if (requestCode == PICK_SONG) {
            song = uri; songTitle = displayName(uri); songInfo.text = songTitle; updateButtons()
        } else if (requestCode == PICK_VOICE) thread {
            try {
                val sample = AudioIo.decode(this, uri).take(Rvc.SR * 30).toFloatArray()
                if (sample.size < Rvc.SR * 5) throw IllegalArgumentException("La muestra debe durar al menos 5 segundos.")
                AudioIo.writeWav(referenceFile, sample)
                ui.post { voice = sample; voiceInfo.text = "Muestra cargada (" + secs(sample.size) + " s)"; updateButtons() }
            } catch (e: Throwable) { ui.post { toast(e.message ?: "No pude leer esa grabación.") } }
        }
    }

    private fun displayName(uri: Uri): String {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) return it.getString(0) ?: "Canción"
        }
        return "Canción seleccionada"
    }

    private fun toggleRecord() {
        if (running) return
        val active = recorder
        if (active == null) {
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), MIC); return
            }
            try {
                recorder = Recorder(this).also { it.start() }
                recordButton.text = "Detener grabación"; voiceInfo.text = "Grabando. Canta sin música de fondo."
            } catch (e: Throwable) { recorder = null; toast(e.message ?: "No pude iniciar el micrófono.") }
        } else {
            recorder = null; recordButton.text = "Grabar mi voz"
            thread {
                try {
                    val sample = active.stop().take(Rvc.SR * 30).toFloatArray()
                    if (sample.size < Rvc.SR * 5) throw IllegalArgumentException("Graba al menos 5 segundos.")
                    AudioIo.writeWav(referenceFile, sample)
                    ui.post { voice = sample; voiceInfo.text = "Tu muestra quedó guardada (" + secs(sample.size) + " s)"; updateButtons() }
                } catch (e: Throwable) { ui.post { toast(e.message ?: "Error de grabación.") } }
            }
        }
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, permissions, results)
        if (code == MIC && results.firstOrNull() == PackageManager.PERMISSION_GRANTED) toggleRecord()
    }

    private fun makeCover() {
        val uri = song ?: return
        if (running || voice.size < Rvc.SR * 5) return
        val reference = voice.copyOf()
        running = true; updateButtons(); progress.visibility = View.VISIBLE
        thread {
            try {
                prepareModels()
                checkSongWorkingSpace(uri)
                setStatus("Cargando el separador…", 100)
                NativeDemucs.loadModel(demucsFile.path)
                val raw = File(folder, "song.f32")
                val prepared = File(folder, "song.prepared")
                val stems = File(folder, "stems").apply { deleteRecursively(); mkdirs() }
                val (rate, channels) = decodeSongToRaw(uri, raw) { p -> setStatus("Leyendo canción…", 100 + (p * 100).toInt()) }
                setStatus("Preparando audio…", 220)
                NativeDemucs.prepareInput(raw.path, rate, channels, prepared.path) { p, stage ->
                    setStatus("Preparando: " + stage, 220 + (p * 80).toInt()); true
                }
                setStatus("Separando voz e instrumentos…", 320)
                NativeDemucs.separate(prepared.path, stems.path, NativeDemucs.SOURCES.toSet(),
                    threads = 1, computeThreads = 0, gpu = true) { p, stage ->
                    setStatus("Separando: " + stage, 320 + (p * 270).toInt()); true
                }
                val vocalStem = File(stems, "vocals.wav")
                if (!vocalStem.isFile) throw IllegalStateException("No se creó la pista vocal.")
                val vocal = readWavMono(vocalStem)
                if (vocal.isEmpty()) throw IllegalStateException("La pista vocal está vacía.")
                SongCoverEngine.loadModel(seedFile.path, minOf(4, Runtime.getRuntime().availableProcessors().coerceAtLeast(1)))
                setStatus("Convirtiendo tu voz…", 680)
                val convertedAtNativeRate = SongCoverEngine.convert(vocal, RATE, reference, Rvc.SR, 20, true, 0)
                if (convertedAtNativeRate.isEmpty()) throw IllegalStateException("Seed-VC no devolvió audio.")
                val convertedRate = SongCoverEngine.outputSampleRate
                if (convertedRate <= 0) throw IllegalStateException("Seed-VC no informó la frecuencia del audio convertido.")
                val converted = if (convertedRate == RATE) convertedAtNativeRate
                    else Dsp.resample(convertedAtNativeRate, convertedRate, RATE)
                setStatus("Mezclando con la instrumental…", 900)
                val temp = File(folder, "final-cover.wav")
                mixStems(stems, converted, temp)
                val outputName = safeName(songTitle) + "-mi-voz.wav"
                saveToDownloads(temp, outputName)
                raw.delete(); prepared.delete(); stems.deleteRecursively(); temp.delete()
                setStatus("¡Lista! Guardada en Descargas: " + outputName, 1000)
                ui.post { toast("Canción creada: " + outputName) }
            } catch (e: Throwable) {
                setStatus("No se pudo completar: " + (e.message ?: e.javaClass.simpleName), progress.progress)
                ui.post { toast("Falló la conversión: " + e.message) }
            } finally {
                try { SongCoverEngine.release() } catch (_: Throwable) {}
                ui.post { running = false; updateButtons() }
            }
        }
    }

    private fun checkSongWorkingSpace(uri: Uri) {
        val extractor = MediaExtractor()
        val seconds: Long
        try {
            extractor.setDataSource(this, uri, null)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: throw IllegalArgumentException("El archivo no contiene una pista de audio.")
            val format = extractor.getTrackFormat(track)
            val durationUs = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else -1L
            seconds = if (durationUs > 0) (durationUs + 999_999L) / 1_000_000L else -1L
        } finally {
            extractor.release()
        }

        val available = StatFs((getExternalFilesDir(null) ?: filesDir).path).availableBytes
        val required = if (seconds > 0) 300_000_000L + seconds * 2_400_000L else 1_800_000_000L
        if (available < required) {
            val freeGb = available / 1_000_000_000.0
            val needGb = required / 1_000_000_000.0
            throw IllegalStateException(
                String.format(Locale.US,
                    "No hay espacio suficiente para procesar esta canción. Libres: %.1f GB; estimados necesarios: %.1f GB.",
                    freeGb, needGb)
            )
        }
    }

    private fun prepareModels() {
        val demucsReady = isVerifiedModel(demucsFile, 50_000_000L, DEMUCS_SHA)
        val seedReady = isVerifiedModel(seedFile, 3_120_809_440L, SEED_SHA)
        val available = StatFs((getExternalFilesDir(null) ?: filesDir).path).availableBytes
        if ((!seedReady || !demucsReady) && available < 3_700_000_000L)
            throw IllegalStateException("Necesitas al menos 3,7 GB libres para descargar los modelos.")
        if (!demucsReady)
            download(DEMUCS_URL, demucsFile, 50_000_000L, DEMUCS_SHA, 0, 80, "Separador Demucs (55 MB)")
        if (!seedReady)
            download(SEED_URL, seedFile, 3_120_809_440L, SEED_SHA, 80, 260, "Modelo Seed-VC (3,12 GB)")
    }

    private fun isVerifiedModel(file: File, minimum: Long, expectedSha: String): Boolean {
        if (!file.isFile || file.length() < minimum) return false
        val marker = File(file.parentFile, file.name + ".sha256")
        if (marker.isFile && marker.readText().trim().equals(expectedSha, true)) return true
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buffer = ByteArray(1024 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        val actual = digest.digest().joinToString("") { "%02x".format(it) }
        if (!actual.equals(expectedSha, true)) {
            file.delete()
            marker.delete()
            return false
        }
        marker.writeText(expectedSha)
        return true
    }

    private fun download(url: String, target: File, minimum: Long, sha: String?, start: Int, span: Int, label: String) {
        val partial = File(target.parentFile, target.name + ".part")
        var offset = partial.length()
        if (offset >= minimum) {
            var valid = true
            if (sha != null) {
                val digest = MessageDigest.getInstance("SHA-256")
                FileInputStream(partial).use { input ->
                    val buffer = ByteArray(1024 * 1024)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        digest.update(buffer, 0, n)
                    }
                }
                val actual = digest.digest().joinToString("") { "%02x".format(it) }
                valid = actual.equals(sha, true)
            }
            if (valid) {
                if (target.exists()) target.delete()
                if (!partial.renameTo(target)) {
                    partial.copyTo(target, overwrite = true)
                    partial.delete()
                }
                return
            }
            partial.delete()
            offset = 0
        }

        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 30_000
        conn.readTimeout = 120_000
        conn.instanceFollowRedirects = true
        conn.setRequestProperty("User-Agent", "VoiceStudioSongCover/1.0")
        conn.setRequestProperty("Accept-Encoding", "identity")
        if (offset > 0) conn.setRequestProperty("Range", "bytes=" + offset + "-")
        try {
            conn.connect()
            val code = conn.responseCode
            if (offset > 0 && code == HttpURLConnection.HTTP_OK) {
                conn.disconnect()
                partial.delete()
                download(url, target, minimum, sha, start, span, label)
                return
            }
            if (code != HttpURLConnection.HTTP_OK && code != HttpURLConnection.HTTP_PARTIAL)
                throw IllegalStateException("El servidor rechazó la descarga (" + code + ").")
            if (offset > 0 && code != HttpURLConnection.HTTP_PARTIAL)
                throw IllegalStateException("El servidor no permitió reanudar la descarga.")

            val responseLength = conn.contentLengthLong
            val total = if (responseLength > 0) offset + responseLength else minimum
            val digest = if (sha == null) null else MessageDigest.getInstance("SHA-256")
            if (digest != null && offset > 0) {
                FileInputStream(partial).use { input ->
                    val buffer = ByteArray(1024 * 1024)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        digest.update(buffer, 0, n)
                    }
                }
            }
            var received = offset
            BufferedInputStream(conn.inputStream).use { input ->
                BufferedOutputStream(FileOutputStream(partial, offset > 0)).use { output ->
                    val buffer = ByteArray(1024 * 1024)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        output.write(buffer, 0, n)
                        digest?.update(buffer, 0, n)
                        received += n
                        val p = (received.toDouble() / total.coerceAtLeast(1)).coerceIn(0.0, 1.0)
                        setStatus(label + ": " + (p * 100).toInt() + "%", start + (p * span).toInt())
                    }
                }
            }
            if (received < minimum)
                throw IllegalStateException("Descarga incompleta. Se conservaron " + received + " bytes para reanudar.")
            if (responseLength > 0 && received != total)
                throw IllegalStateException("La descarga no alcanzó el tamaño esperado. Se conservará para reanudar.")
            if (sha != null) {
                val actual = digest!!.digest().joinToString("") { "%02x".format(it) }
                if (!actual.equals(sha, true)) {
                    partial.delete()
                    throw IllegalStateException("Falló la verificación de integridad del separador.")
                }
            }
            if (target.exists()) target.delete()
            if (!partial.renameTo(target)) {
                partial.copyTo(target, overwrite = true)
                partial.delete()
            }
            if (sha != null) File(target.parentFile, target.name + ".sha256").writeText(sha)
        } finally {
            conn.disconnect()
        }
    }

    private fun decodeSongToRaw(uri: Uri, output: File, report: (Float) -> Unit): Pair<Int, Int> {
        val extractor = MediaExtractor()
        var decoder: MediaCodec? = null
        try {
            extractor.setDataSource(this, uri, null)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: throw IllegalArgumentException("El archivo no contiene audio.")
            extractor.selectTrack(track)
            val sourceFormat = extractor.getTrackFormat(track)
            val mime = sourceFormat.getString(MediaFormat.KEY_MIME) ?: throw IllegalArgumentException("Formato desconocido.")
            var rate = sourceFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channels = sourceFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            decoder = MediaCodec.createDecoderByType(mime); decoder.configure(sourceFormat, null, null, 0); decoder.start()
            var encoding = AudioFormat.ENCODING_PCM_16BIT
            var inputDone = false; var outputDone = false; var bytesDecoded = 0L
            val duration = if (sourceFormat.containsKey(MediaFormat.KEY_DURATION)) sourceFormat.getLong(MediaFormat.KEY_DURATION) else -1L
            BufferedOutputStream(FileOutputStream(output)).use { out ->
                val floats = ByteBuffer.allocate(64 * 1024).order(ByteOrder.LITTLE_ENDIAN)
                val info = MediaCodec.BufferInfo()
                while (!outputDone) {
                    if (!inputDone) {
                        val i = decoder.dequeueInputBuffer(10_000)
                        if (i >= 0) {
                            val b = decoder.getInputBuffer(i)!!
                            val size = extractor.readSampleData(b, 0)
                            if (size < 0) { decoder.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inputDone = true }
                            else { decoder.queueInputBuffer(i, 0, size, extractor.sampleTime, 0); extractor.advance() }
                        }
                    }
                    val o = decoder.dequeueOutputBuffer(info, 10_000)
                    if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        val f = decoder.outputFormat
                        rate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE); channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        if (f.containsKey(MediaFormat.KEY_PCM_ENCODING)) encoding = f.getInteger(MediaFormat.KEY_PCM_ENCODING)
                    } else if (o >= 0) {
                        val pcm = decoder.getOutputBuffer(o)!!
                        pcm.position(info.offset); pcm.limit(info.offset + info.size); pcm.order(ByteOrder.LITTLE_ENDIAN)
                        val bps = if (encoding == AudioFormat.ENCODING_PCM_FLOAT || encoding == AudioFormat.ENCODING_PCM_32BIT) 4
                            else if (encoding == AudioFormat.ENCODING_PCM_8BIT) 1 else 2
                        val frames = info.size / (bps * channels)
                        repeat(frames) {
                            val l = readPcm(pcm, encoding)
                            val r = if (channels > 1) readPcm(pcm, encoding) else l
                            repeat((channels - 2).coerceAtLeast(0)) { readPcm(pcm, encoding) }
                            if (floats.remaining() < 8) { out.write(floats.array(), 0, floats.position()); floats.clear() }
                            floats.putFloat(l); floats.putFloat(r)
                        }
                        bytesDecoded += info.size; decoder.releaseOutputBuffer(o, false)
                        if (duration > 0 && info.presentationTimeUs >= 0)
                            report((info.presentationTimeUs.toDouble() / duration).toFloat().coerceIn(0f, 1f))
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                    }
                }
                if (floats.position() > 0) out.write(floats.array(), 0, floats.position())
            }
            if (bytesDecoded == 0L) throw IllegalStateException("No pude decodificar la canción.")
            return rate to 2
        } finally {
            try { decoder?.stop() } catch (_: Throwable) {}
            try { decoder?.release() } catch (_: Throwable) {}
            extractor.release()
        }
    }

    private fun readPcm(b: ByteBuffer, encoding: Int): Float = when (encoding) {
        AudioFormat.ENCODING_PCM_FLOAT -> b.float.coerceIn(-1f, 1f)
        AudioFormat.ENCODING_PCM_32BIT -> (b.int.toDouble() / 2147483648.0).toFloat().coerceIn(-1f, 1f)
        AudioFormat.ENCODING_PCM_8BIT -> ((b.get().toInt() and 255) - 128) / 128f
        else -> b.short.toInt() / 32768f
    }

    private fun readWavMono(file: File): FloatArray {
        val count = ((file.length() - 44).coerceAtLeast(0) / 4).toInt()
        val out = FloatArray(count)
        FileInputStream(file).use { input ->
            skipFully(input, 44)
            val bytes = ByteArray(64 * 1024); val carry = ByteArray(4)
            var carryCount = 0; var index = 0
            while (true) {
                val n = input.read(bytes); if (n < 0) break
                val block = ByteArray(carryCount + n)
                System.arraycopy(carry, 0, block, 0, carryCount); System.arraycopy(bytes, 0, block, carryCount, n)
                val usable = block.size - block.size % 4
                val bb = ByteBuffer.wrap(block, 0, usable).order(ByteOrder.LITTLE_ENDIAN)
                while (bb.remaining() >= 4 && index < out.size)
                    out[index++] = (bb.short.toInt() + bb.short.toInt()) / 65536f
                carryCount = block.size - usable
                if (carryCount > 0) System.arraycopy(block, usable, carry, 0, carryCount)
            }
        }
        return out
    }

    private fun mixStems(dir: File, converted: FloatArray, output: File) {
        val stems = listOf("drums.wav", "bass.wav", "other.wav", "guitar.wav", "piano.wav")
            .map { File(dir, it) }.filter { it.isFile && it.length() > 44 }
        if (stems.isEmpty()) throw IllegalStateException("No encontré las pistas instrumentales.")
        val frames = max(stems.maxOf { ((it.length() - 44) / 4).toInt() }, converted.size)
        val left = FloatArray(frames); val right = FloatArray(frames)
        stems.forEach { addStem(it, left, right) }
        for (i in converted.indices) { left[i] += converted[i]; right[i] += converted[i] }
        var peak = 0f
        for (i in 0 until frames) peak = max(peak, max(abs(left[i]), abs(right[i])))
        writeWav(output, left, right, if (peak > 0.96f) 0.96f / peak else 1f)
    }

    private fun addStem(file: File, left: FloatArray, right: FloatArray) {
        FileInputStream(file).use { input ->
            skipFully(input, 44)
            val bytes = ByteArray(64 * 1024); val carry = ByteArray(4)
            var carryCount = 0; var frame = 0
            while (true) {
                val n = input.read(bytes); if (n < 0) break
                var offset = 0
                if (carryCount > 0) {
                    val take = minOf(4 - carryCount, n)
                    System.arraycopy(bytes, 0, carry, carryCount, take); carryCount += take; offset += take
                    if (carryCount == 4) {
                        val b = ByteBuffer.wrap(carry).order(ByteOrder.LITTLE_ENDIAN)
                        if (frame < left.size) left[frame] += b.short / 32768f
                        if (frame < right.size) right[frame] += b.short / 32768f
                        frame++; carryCount = 0
                    }
                }
                val whole = ((n - offset) / 4) * 4
                val b = ByteBuffer.wrap(bytes, offset, whole).order(ByteOrder.LITTLE_ENDIAN)
                while (b.remaining() >= 4) {
                    if (frame < left.size) left[frame] += b.short / 32768f
                    if (frame < right.size) right[frame] += b.short / 32768f
                    frame++
                }
                carryCount = n - offset - whole
                if (carryCount > 0) System.arraycopy(bytes, offset + whole, carry, 0, carryCount)
            }
        }
    }

    private fun writeWav(file: File, left: FloatArray, right: FloatArray, gain: Float) {
        val frames = minOf(left.size, right.size); val dataSize = frames.toLong() * 4
        if (dataSize > Int.MAX_VALUE - 36) throw IllegalStateException("La canción es demasiado larga para WAV.")
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        header.put("RIFF".toByteArray()).putInt(36 + dataSize.toInt()).put("WAVE".toByteArray())
        header.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(2).putInt(RATE)
            .putInt(RATE * 4).putShort(4).putShort(16).put("data".toByteArray()).putInt(dataSize.toInt())
        BufferedOutputStream(FileOutputStream(file)).use { out ->
            out.write(header.array()); val b = ByteBuffer.allocate(64 * 1024).order(ByteOrder.LITTLE_ENDIAN)
            for (i in 0 until frames) {
                if (b.remaining() < 4) { out.write(b.array(), 0, b.position()); b.clear() }
                b.putShort((left[i] * gain).coerceIn(-1f, 1f).times(32767f).toInt().toShort())
                b.putShort((right[i] * gain).coerceIn(-1f, 1f).times(32767f).toInt().toShort())
            }
            if (b.position() > 0) out.write(b.array(), 0, b.position())
        }
    }

    private fun saveToDownloads(file: File, name: String) {
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name); put(MediaStore.Downloads.MIME_TYPE, "audio/wav")
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IllegalStateException("Android no permitió guardar en Descargas.")
        try {
            contentResolver.openOutputStream(uri)?.use { out -> FileInputStream(file).use { it.copyTo(out) } }
                ?: throw IllegalStateException("No se pudo escribir el audio final.")
            values.clear(); values.put(MediaStore.Downloads.IS_PENDING, 0)
            contentResolver.update(uri, values, null, null)
        } catch (e: Throwable) { contentResolver.delete(uri, null, null); throw e }
    }

    private fun skipFully(input: InputStream, count: Long) {
        var left = count
        while (left > 0) { val n = input.skip(left); if (n <= 0) { if (input.read() < 0) break else left-- } else left -= n }
    }
    private fun setStatus(text: String, amount: Int) {
        ui.post { if (::status.isInitialized) status.text = text; if (::progress.isInitialized) progress.progress = amount.coerceIn(0, 1000) }
    }
    private fun safeName(value: String) = value.substringBeforeLast('.', value)
        .replace(Regex("[^A-Za-z0-9 _-]"), "").trim().replace(Regex("\\s+"), "_").take(48).ifBlank { "cancion" }
    private fun secs(samples: Int) = String.format(Locale.US, "%.1f", samples.toFloat() / Rvc.SR)
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()

    companion object {
        private const val PICK_VOICE = 901
        private const val PICK_SONG = 902
        private const val MIC = 903
        private const val RATE = 44_100
        private const val DEMUCS_URL = "https://huggingface.co/adefossez/HTDemucs-6s/resolve/3c5ee475be622df764938de97e4281a7b07ffa58/5c90dfd2.safetensors"
        private const val DEMUCS_SHA = "d2a1745f0744721f6b8ca5bf469b67c651ea5ed1b52998cab033b2158609d411"
        private const val SEED_URL = "https://huggingface.co/audio-cpp/audio.cpp-gguf/resolve/6f45df32f8fb283e4cfce3d3e1cb7688986fcbe6/SeedVC-MLX-GGUF/seed-vc-mlx-q8_0.gguf"
        private const val SEED_SHA = "17aaccb16e230a5b105187b7bccf3a67ec9899047cddac255c335c73091a88c8"
    }
}
