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
import android.util.Xml
import androidx.core.content.FileProvider
import androidx.core.content.edit
import java.io.DataInputStream
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.DigestInputStream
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
import uniffi.organizer.openSmsXmlFile

class BackupFileProvider : FileProvider()

internal data class BackupInfo(val created: Long, val count: Int, val checksum: String)
internal data class BackupCatalog(val latest: BackupInfo?, val older: List<BackupInfo>)
internal data class RestoreResult(val added: Int, val existing: Int, val pending: Int)

private const val LEGACY_FORMAT = "Folio SMS 1"
private const val MAX_BYTES = 128L * 1024 * 1024
private const val MAX_MESSAGES = 250_000
private const val MAX_FIELD = 1024 * 1024
private val operations = Mutex()
internal val backupRevision = MutableStateFlow(0L)
private val historyName = Regex("""([0-9]+)-([0-9]+)-([A-Za-z0-9_-]{43}=)\.xml""")

// XML 1.0 cannot hold these characters, even escaped. GSM texts can contain a form feed.
private val notXml = Regex("""[^\t\n\r\x20-\uD7FF\uE000-\uFFFD\x{10000}-\x{10FFFF}]""")

/** Backup and restore must both compare the text that the file can hold. */
private fun String.xmlText() = replace(notXml, "\uFFFD")

// The last millisecond of the year 9999, which is also the limit when reading a backup.
private fun Long.backupTime() = coerceIn(0L, 253_402_300_799_999L)

private class NoMessages : IllegalArgumentException()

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

    fun updateDigest(digest: MessageDigest) {
        digest.update("$type:$date:$sent:$flags:${address.length}:$address${body.length}:$body".toByteArray())
    }
}

private fun DataInputStream.text(): String {
    val size = readInt()
    require(size in 0..MAX_FIELD)
    return ByteArray(size).also { readFully(it) }.decodeToString(throwOnInvalidSequence = true).xmlText()
}

// SHA-256 covers the version, timestamp, every length-prefixed record, and the zero end marker.
private suspend fun readLegacy(file: File, visit: (TextMessage) -> Unit) {
    require(file.length() in 1..MAX_BYTES)
    val digest = MessageDigest.getInstance("SHA-256")
    val input = DigestInputStream(file.inputStream().buffered(), digest)
    DataInputStream(input).use { data ->
        require(data.readUTF() == LEGACY_FORMAT)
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
            visit(sms)
            count++
        }
        input.on(false)
        val sum = digest.digest()
        val expected = ByteArray(sum.size).also { data.readFully(it) }
        require(sum.contentEquals(expected) && data.read() == -1 && count > 0)
    }
}

internal class RestorePreview(
    val info: BackupInfo, internal val file: File, val existing: Int, val sent: Int,
    val firstDate: Long, val lastDate: Long,
) : AutoCloseable {
    val missing get() = info.count - existing
    override fun close() { file.delete() }
}

private fun snapshotDigest(created: Long) = MessageDigest.getInstance("SHA-256").apply {
    update("$created:".toByteArray())
}

private suspend fun inspect(file: File, visit: (Int, TextMessage) -> Unit = { _, _ -> }): BackupInfo {
    require(file.length() in 1..MAX_BYTES)
    return requireNotNull(openSmsXmlFile(file.path)).use { xml ->
        var batch = requireNotNull(xml.nextBatch())
        val created = xml.backupDate()
        val digest = snapshotDigest(created)
        var count = 0
        while (batch.isNotEmpty()) {
            currentCoroutineContext().ensureActive()
            for (row in batch) {
                val type = if (row.outgoing) Sms.MESSAGE_TYPE_SENT else Sms.MESSAGE_TYPE_INBOX
                val flags = (if (row.read) 1 else 0) or (if (row.locked) 2 else 0)
                val sms = TextMessage(type, row.receivedAt, row.sentAt, row.address, row.body, flags)
                sms.updateDigest(digest)
                visit(count++, sms)
            }
            batch = requireNotNull(xml.nextBatch())
        }
        val sum = digest.digest().encoded()
        xml.checksum()?.let { require(it == sum) }
        BackupInfo(created, count, sum)
    }
}

private suspend fun writeSnapshot(file: File, created: Long = System.currentTimeMillis(),
    records: suspend ((TextMessage) -> Unit) -> Unit): BackupInfo {
    val digest = snapshotDigest(created)
    // Reserve a fixed-size header so counts and integrity metadata take one provider scan.
    fun header(count: Int, sum: String) =
        """<?xml version="1.0" encoding="UTF-8"?>
<smses count="$count"${" ".repeat(7 - count.toString().length)}backup_date="$created" textman_checksum="$sum">
""".toByteArray()
    file.outputStream().use { stream ->
        stream.write(header(0, " ".repeat(44)))
        val xml = Xml.newSerializer().apply { setOutput(stream.buffered(), "UTF-8") }
        var count = 0
        records { sms ->
            require(++count <= MAX_MESSAGES && stream.channel.position() < MAX_BYTES)
            sms.updateDigest(digest)
            xml.startTag(null, "sms")
                .attribute(null, "address", sms.address).attribute(null, "body", sms.body)
                .attribute(null, "type", sms.type.toString()).attribute(null, "date", sms.date.toString())
                .attribute(null, "date_sent", sms.sent.toString()).attribute(null, "read", (sms.flags and 1).toString())
                .attribute(null, "locked", (sms.flags shr 1).toString())
                .endTag(null, "sms").text("\n")
        }
        if (count == 0) throw NoMessages()
        xml.flush()
        stream.write("</smses>".toByteArray())
        stream.channel.position(0)
        stream.write(header(count, digest.digest().encoded()))
        stream.fd.sync()
    }
    return inspect(file)
}

internal class SmsBackup(context: Context) {
    private val app = context.applicationContext
    private val local = File(app.noBackupFilesDir, "messages.xml")
    private val history = File(app.noBackupFilesDir, "backup-history")
    private val shares = File(app.cacheDir, "shared-backups")
    private val staging = File(app.cacheDir, "restore")
    private val prefs = app.getSharedPreferences("backups", Context.MODE_PRIVATE)

    val keepLatestOnly get() = prefs.getBoolean("latest_only", true)

    /** When the last automatic backup failed, or 0 once a later run succeeds or has nothing to save. */
    val automaticFailure get() = prefs.getLong("failed_at", 0L)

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
                visit(TextMessage(it.getInt(0), it.getLong(1).backupTime(), it.getLong(6).backupTime(), address.xmlText(), it.getString(3).xmlText(), flags))
            }
        }
        check(canRead())
    }

    suspend fun setKeepLatestOnly(enabled: Boolean): Boolean = serialized {
        prefs.savePolicy(keepLatestOnly, enabled) { putBoolean("latest_only", it) }
    }

    // Only private files from earlier installs can use the old format. Never replace
    // an existing XML snapshot or discard an old file if conversion fails.
    private suspend fun migrateLegacy() {
        val latest = File(app.noBackupFilesDir, "messages.folio")
        val files = listOf(latest) + history.listFiles().orEmpty().filter { it.extension == "folio" }
        for (source in files.filter { it.isFile }) {
            val temp = File.createTempFile("folio-", ".tmp", source.parentFile)
            try {
                val created = DataInputStream(source.inputStream()).use { it.readUTF(); it.readLong() }
                val converted = writeSnapshot(temp, created) { emit -> readLegacy(source, emit) }
                val target = if (source == latest && !local.exists()) local else historyFile(converted)
                history.mkdirs()
                if (target.exists()) check(inspect(target) == converted)
                else Files.move(temp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
                source.delete()
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // A damaged legacy file must not hide valid backups.
            } finally { temp.delete() }
        }
    }

    suspend fun catalog(): BackupCatalog = serialized {
        migrateLegacy()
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
        try {
            save { schedule.cadence == cadence }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: NoMessages) {
            prefs.edit { remove("failed_at") }
            backupRevision.update { it + 1L }
            null
        } catch (failure: Exception) {
            // Settings reports lost SMS access from the permission itself.
            if (!canRead()) return@serialized null
            prefs.edit { putLong("failed_at", System.currentTimeMillis()) }
            backupRevision.update { it + 1L }
            throw failure
        }
    }

    private suspend fun readLocal(): BackupInfo? = try {
        if (local.exists()) inspect(local) else null
    } catch (_: IllegalArgumentException) {
        null
    }

    private fun historyFile(info: BackupInfo): File {
        val sum = info.checksum.replace('/', '_').replace('+', '-')
        return File(history, "${info.created}-${info.count}-$sum.xml")
    }

    private suspend fun save(stillEnabled: () -> Boolean): BackupInfo? {
        migrateLegacy()
        val temp = File.createTempFile("folio-", ".tmp", local.parentFile)
        try {
            val info = writeSnapshot(temp, records = ::phoneMessages)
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
            prefs.edit { remove("failed_at") }
            backupRevision.update { it + 1L }
            return info
        } finally {
            temp.delete()
        }
    }

    suspend fun share(expected: BackupInfo): Intent = serialized {
        shares.mkdirs()
        val copy = File.createTempFile("TextMan-", ".xml", shares)
        try {
            local.copyTo(copy, overwrite = true)
            check(inspect(copy) == expected)
            val uri = FileProvider.getUriForFile(app, "${app.packageName}.backups", copy)
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "application/xml"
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
        val copy = File.createTempFile("snapshot-", ".xml", staging)
        try {
            val source = when {
                older != null -> historyFile(older).inputStream()
                uri == null -> local.inputStream()
                else -> checkNotNull(app.contentResolver.openInputStream(uri))
            }
            source.use { copyBounded(it, copy) }
            val digest = MessageDigest.getInstance("SHA-256")
            val remaining = HashMap<String, Int>()
            var sent = 0
            var firstDate = Long.MAX_VALUE
            var lastDate = 0L
            val info = inspect(copy) { _, sms ->
                val key = sms.identity(digest)
                remaining[key] = (remaining[key] ?: 0) + 1
                if (sms.type == Sms.MESSAGE_TYPE_SENT) sent++
                firstDate = minOf(firstDate, sms.date)
                lastDate = maxOf(lastDate, sms.date)
            }
            check(older == null || info == older)
            // Each phone row covers only one copy. Read and lock flags may have changed.
            var existing = 0
            phoneMessages { sms ->
                val key = sms.identity(digest)
                val copies = remaining[key] ?: return@phoneMessages
                if (copies == 1) remaining.remove(key) else remaining[key] = copies - 1
                existing++
            }
            RestorePreview(info, copy, existing, sent, firstDate, lastDate)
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
        // Recheck the file and inbox because messages may have arrived during confirmation.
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
