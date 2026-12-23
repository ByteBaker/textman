package dev.bytebaker.folio

import android.Manifest
import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Telephony.Sms
import android.util.Base64
import androidx.core.content.FileProvider
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.io.InputStream
import java.io.UTFDataFormatException
import java.nio.charset.CharacterCodingException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.DigestInputStream
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.BitSet
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import uniffi.organizer.readSmsBackupXml

class BackupFileProvider : FileProvider()

internal data class BackupInfo(val created: Long, val count: Int, val checksum: String)
internal data class BackupCatalog(val latest: BackupInfo?, val older: List<BackupInfo>)
internal data class RestoreResult(val added: Int, val existing: Int, val pending: Int)

private const val FORMAT = "Folio SMS 1"
private const val MAX_BYTES = 128L * 1024 * 1024
private const val MAX_XML_BYTES = 8L * 1024 * 1024
private const val MAX_MESSAGES = 250_000
private const val MAX_FIELD = 1024 * 1024
private val operations = Mutex()
internal val backupRevision = MutableStateFlow(0L)
private val historyName = Regex("""([0-9]+)-([0-9]+)-([A-Za-z0-9_-]{43}=)\.folio""")

private fun ByteArray.encoded() = Base64.encodeToString(this, Base64.NO_WRAP)

private data class TextMessage(
    val type: Int, val date: Long, val sent: Long, val address: String, val body: String, val flags: Int,
) {
    // Independent of Android row IDs and mutable read/lock flags. Keep large bodies out of the index.
    fun identity(digest: MessageDigest) =
        digest.digest("$type:$date:$sent:${address.length}:$address$body".toByteArray()).encoded()

    fun values() = ContentValues().apply {
        put(Sms.TYPE, type)
        put(Sms.DATE, date)
        put(Sms.DATE_SENT, sent)
        put(Sms.ADDRESS, address)
        put(Sms.BODY, body)
        put(Sms.READ, flags and 1)
        put(Sms.LOCKED, flags shr 1)
        put(Sms.SEEN, 1)
    }

    fun write(out: DataOutputStream) {
        out.writeByte(type)
        out.writeLong(date)
        out.writeLong(sent)
        for (field in listOf(address, body)) {
            val bytes = field.toByteArray()
            require(bytes.size <= MAX_FIELD)
            out.writeInt(bytes.size)
            out.write(bytes)
        }
        out.writeByte(flags)
    }
}

private fun DataInputStream.text(): String {
    val size = readInt()
    require(size in 0..MAX_FIELD)
    return ByteArray(size).also { readFully(it) }.decodeToString(throwOnInvalidSequence = true)
}

// SHA-256 covers the version, timestamp, every length-prefixed record, and the zero end marker.
private suspend fun inspect(file: File, visit: (Int, TextMessage) -> Unit = { _, _ -> }): BackupInfo {
    require(file.length() in 1..MAX_BYTES)
    val digest = MessageDigest.getInstance("SHA-256")
    val input = DigestInputStream(file.inputStream().buffered(), digest)
    return DataInputStream(input).use { data ->
        require(data.readUTF() == FORMAT)
        val created = data.readLong()
        require(created > 0)
        var count = 0
        while (true) {
            currentCoroutineContext().ensureActive()
            val type = data.readUnsignedByte()
            if (type == 0) break
            require(type == Sms.MESSAGE_TYPE_INBOX || type == Sms.MESSAGE_TYPE_SENT)
            val sms = TextMessage(type, data.readLong(), data.readLong(), data.text(), data.text(), data.readUnsignedByte())
            require(sms.address.isNotBlank() && sms.date >= 0 && sms.flags in 0..3 && count < MAX_MESSAGES)
            visit(count++, sms)
        }
        input.on(false)
        val sum = digest.digest()
        val expected = ByteArray(sum.size).also { data.readFully(it) }
        require(sum.contentEquals(expected) && data.read() == -1 && count > 0)
        BackupInfo(created, count, sum.encoded())
    }
}

internal class RestorePreview(val info: BackupInfo, internal val file: File, val xml: Boolean = false) : AutoCloseable {
    override fun close() { file.delete() }
}

private suspend fun writeSnapshot(file: File, records: suspend ((TextMessage) -> Unit) -> Unit): BackupInfo {
    val digest = MessageDigest.getInstance("SHA-256")
    file.outputStream().use { stream ->
        val output = DigestOutputStream(stream.buffered(), digest)
        val data = DataOutputStream(output)
        data.writeUTF(FORMAT)
        data.writeLong(System.currentTimeMillis())
        var count = 0
        records { sms ->
            sms.write(data)
            require(++count <= MAX_MESSAGES && data.size() <= MAX_BYTES)
        }
        data.writeByte(0)
        output.on(false)
        data.write(digest.digest())
        data.flush()
        stream.fd.sync()
    }
    return inspect(file)
}

internal class SmsBackup(context: Context) {
    private val app = context.applicationContext
    private val local = File(app.noBackupFilesDir, "messages.folio")
    private val history = File(app.noBackupFilesDir, "backup-history")
    private val shares = File(app.cacheDir, "shared-backups")
    private val staging = File(app.cacheDir, "restore")
    private val prefs = app.getSharedPreferences("backups", Context.MODE_PRIVATE)

    val keepLatestOnly get() = prefs.getBoolean("latest_only", true)

    private suspend fun <T> serialized(action: suspend () -> T) =
        withContext(Dispatchers.IO) { operations.withLock { action() } }

    private fun canRead() = app.checkSelfPermission(Manifest.permission.READ_SMS) == PackageManager.PERMISSION_GRANTED

    private suspend fun phoneMessages(visit: (TextMessage) -> Unit) {
        check(canRead())
        val columns = arrayOf(Sms.TYPE, Sms.DATE, Sms.ADDRESS, Sms.BODY, Sms.READ, Sms.LOCKED, Sms.DATE_SENT)
        val types = arrayOf(Sms.MESSAGE_TYPE_INBOX.toString(), Sms.MESSAGE_TYPE_SENT.toString())
        val cursor = checkNotNull(app.contentResolver.query(Sms.CONTENT_URI, columns,
            "${Sms.TYPE} IN (?, ?)", types, Sms._ID))
        cursor.use {
            while (it.moveToNext()) {
                currentCoroutineContext().ensureActive()
                val address = it.getString(2)
                if (address.isNullOrBlank() || it.isNull(3)) continue
                val flags = (if (it.getInt(4) == 0) 0 else 1) or (if (it.getInt(5) == 0) 0 else 2)
                visit(TextMessage(it.getInt(0), it.getLong(1), it.getLong(6), address, it.getString(3), flags))
            }
        }
        check(canRead())
    }

    suspend fun setKeepLatestOnly(enabled: Boolean): Boolean = serialized {
        prefs.savePolicy(keepLatestOnly, enabled) { putBoolean("latest_only", it) }
    }

    suspend fun catalog(): BackupCatalog = serialized {
        // Each share gets a fresh immutable URI so an earlier recipient cannot read a later backup.
        val cutoff = System.currentTimeMillis() - 86_400_000L
        for (dir in listOf(shares, staging)) {
            dir.listFiles()?.filter { it.lastModified() < cutoff }?.forEach { it.delete() }
        }
        for (dir in listOf(local.parentFile, history)) {
            dir?.listFiles()?.filter {
                it.name.startsWith("folio-") && it.extension == "tmp" && it.lastModified() < cutoff
            }?.forEach { it.delete() }
        }
        val latest = readLocal()
        val older = history.listFiles().orEmpty().mapNotNull { file ->
            val parts = historyName.matchEntire(file.name)?.groupValues ?: return@mapNotNull null
            val created = parts[1].toLongOrNull() ?: return@mapNotNull null
            val count = parts[2].toIntOrNull() ?: return@mapNotNull null
            BackupInfo(created, count, parts[3].replace('_', '/').replace('-', '+'))
        }.filter { it != latest }.sortedByDescending { it.created }
        BackupCatalog(latest, older)
    }

    suspend fun latest(): BackupInfo? = catalog().latest

    suspend fun create(): BackupInfo = serialized { checkNotNull(save { true }) }

    suspend fun createScheduled(): BackupInfo? = serialized {
        val schedule = BackupSchedule(app)
        val cadence = schedule.cadence
        if (cadence == BackupCadence.OFF || !canRead()) return@serialized null
        save { schedule.cadence == cadence }
    }

    private suspend fun readLocal(): BackupInfo? = try {
        if (local.exists()) inspect(local) else null
    } catch (_: IllegalArgumentException) {
        null
    } catch (_: EOFException) {
        null
    } catch (_: UTFDataFormatException) {
        null
    } catch (_: CharacterCodingException) {
        null
    }

    private fun historyFile(info: BackupInfo): File {
        val sum = info.checksum.replace('/', '_').replace('+', '-')
        return File(history, "${info.created}-${info.count}-$sum.folio")
    }

    private suspend fun save(stillEnabled: () -> Boolean): BackupInfo? {
        val temp = File.createTempFile("folio-", ".tmp", local.parentFile)
        try {
            val info = writeSnapshot(temp, ::phoneMessages)
            check(canRead())
            if (!stillEnabled()) return null
            val latestOnly = keepLatestOnly
            if (!latestOnly) readLocal()?.let { previous ->
                history.mkdirs()
                val older = File.createTempFile("folio-", ".tmp", history)
                try {
                    local.inputStream().use { copyBounded(it, older, sync = true) }
                    check(inspect(older) == previous)
                    Files.move(older.toPath(), historyFile(previous).toPath(),
                        StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                } finally {
                    older.delete()
                }
            }
            currentCoroutineContext().ensureActive()
            if (!stillEnabled()) return null
            Files.move(temp.toPath(), local.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            if (latestOnly) history.listFiles().orEmpty().forEach { file ->
                if (historyName.matches(file.name)) file.delete()
            }
            backupRevision.update { it + 1L }
            return info
        } finally {
            temp.delete()
        }
    }

    suspend fun share(expected: BackupInfo): Intent = serialized {
        shares.mkdirs()
        val copy = File.createTempFile("TextMan-", ".folio", shares)
        try {
            local.copyTo(copy, overwrite = true)
            check(inspect(copy) == expected)
            val uri = FileProvider.getUriForFile(app, "${app.packageName}.backups", copy)
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "application/octet-stream"
                putExtra(Intent.EXTRA_STREAM, uri)
                clipData = ClipData.newUri(app.contentResolver, "TextMan SMS backup", uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            Intent.createChooser(send, "Share backup")
        } catch (failure: Exception) {
            copy.delete()
            throw failure
        }
    }

    suspend fun preview(uri: Uri? = null, older: BackupInfo? = null): RestorePreview = serialized {
        require(uri == null || older == null)
        require(uri == null || uri.scheme == "content")
        staging.mkdirs()
        val copy = File.createTempFile("snapshot-", ".folio", staging)
        try {
            val source = when {
                older != null -> historyFile(older).inputStream()
                uri == null -> local.inputStream()
                else -> checkNotNull(app.contentResolver.openInputStream(uri))
            }
            source.use { copyBounded(it, copy) }
            // The native snapshot starts with the two-byte length of its format name.
            if (uri == null || copy.inputStream().use { it.read() } == 0) {
                val info = inspect(copy)
                check(older == null || info == older)
                RestorePreview(info, copy)
            } else {
                require(copy.length() in 1..MAX_XML_BYTES)
                val messages = requireNotNull(readSmsBackupXml(copy.readBytes()))
                val info = writeSnapshot(copy) { write ->
                    for (sms in messages) {
                        currentCoroutineContext().ensureActive()
                        val type = if (sms.outgoing) Sms.MESSAGE_TYPE_SENT else Sms.MESSAGE_TYPE_INBOX
                        val flags = (if (sms.read) 1 else 0) or (if (sms.locked) 2 else 0)
                        write(TextMessage(type, sms.receivedAt, sms.sentAt, sms.address, sms.body, flags))
                    }
                }
                RestorePreview(info, copy, xml = true)
            }
        } catch (failure: Exception) {
            copy.delete()
            throw failure
        }
    }

    private suspend fun copyBounded(input: InputStream, target: File, sync: Boolean = false) {
        target.outputStream().use { output ->
            val buffer = ByteArray(32 * 1024)
            var total = 0L
            while (true) {
                currentCoroutineContext().ensureActive()
                val size = input.read(buffer)
                if (size < 0) break
                total += size
                require(size > 0 && total <= MAX_BYTES)
                output.write(buffer, 0, size)
            }
            if (sync) output.fd.sync()
        }
    }

    suspend fun restore(preview: RestorePreview): RestoreResult = serialized {
        check(app.holdsSmsRole())
        val digest = MessageDigest.getInstance("SHA-256")
        val present = HashMap<String, IntArray>()
        val verified = inspect(preview.file) { _, sms ->
            present.getOrPut(sms.identity(digest)) { IntArray(4) }
        }
        check(verified == preview.info)
        phoneMessages { sms ->
            present[sms.identity(digest)]?.let { flags -> flags[sms.flags]++ }
        }
        // Consume exact occurrences first. A changed read/lock flag alone never creates a duplicate.
        val matched = BitSet()
        inspect(preview.file) { index, sms ->
            val flags = present[sms.identity(digest)]
            if (flags != null && flags[sms.flags] > 0) {
                matched.set(index)
                flags[sms.flags]--
            }
        }
        var existing = 0
        var added = 0
        var stopped = false
        inspect(preview.file) { index, sms ->
            if (stopped) return@inspect
            val flags = present[sms.identity(digest)]
            val other = flags?.indexOfFirst { it > 0 } ?: -1
            if (matched[index]) {
                existing++
            } else if (flags != null && other >= 0) {
                flags[other]--
                existing++
            } else {
                try {
                    if (canRead() && app.holdsSmsRole() && app.contentResolver.insert(Sms.CONTENT_URI, sms.values()) != null) {
                        added++
                    } else stopped = true
                } catch (_: RuntimeException) {
                    stopped = true
                }
            }
        }
        RestoreResult(added, existing, verified.count - added - existing)
    }
}
