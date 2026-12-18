package seeyuer.sayin.translation

import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructStat
import java.io.File
import java.io.FileDescriptor
import java.io.FileOutputStream
import java.io.InputStream
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.ensureActive

class ModelIntegrityException : Exception()

internal data class FileIdentity(
    val device: Long, val inode: Long, val bytes: Long, val offset: Long,
    val modified: Long, val modifiedNanos: Long, val changed: Long, val changedNanos: Long,
) {
    companion object {
        private fun identity(stat: StructStat, offset: Long): FileIdentity {
            if (!OsConstants.S_ISREG(stat.st_mode)) throw ModelIntegrityException()
            return FileIdentity(stat.st_dev, stat.st_ino, stat.st_size, offset,
                stat.st_mtim.tv_sec, stat.st_mtim.tv_nsec, stat.st_ctim.tv_sec, stat.st_ctim.tv_nsec)
        }

        fun read(fd: FileDescriptor, offset: Long): FileIdentity = identity(Os.fstat(fd), offset)

        fun read(file: File): FileIdentity? = try {
            identity(Os.stat(file.path), 0)
        } catch (_: ErrnoException) {
            null
        } catch (_: ModelIntegrityException) {
            null
        }
    }
}

/** Hash the descriptor that will be passed to the native loader. */
internal fun verifyOpenModel(
    fd: FileDescriptor, model: GgufModel, cancelled: () -> Boolean, progress: (Long) -> Unit,
): Boolean {
    val digest = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(1024 * 1024)
    var read = 0L
    while (read < model.bytes && !cancelled()) {
        val count = Os.pread(fd, buffer, 0, minOf(model.bytes - read, buffer.size.toLong()).toInt(), read)
        if (count <= 0) return false
        digest.update(buffer, 0, count)
        read += count
        progress(read)
    }
    return !cancelled() && read == model.bytes && digest.digest().hex() == model.sha256
}

private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }

/** Copies into a private staging path. Only its caller publishes the verified artifact. */
suspend fun copyVerifiedModelFile(
    input: InputStream,
    destination: File,
    expectedBytes: Long,
    sha256: String,
    progress: (Long) -> Unit,
) {
    val digest = MessageDigest.getInstance("SHA-256")
    var copied = 0L
    FileOutputStream(destination).use { output ->
        val buffer = ByteArray(1024 * 1024)
        while (true) {
            coroutineContext.ensureActive()
            val count = input.read(buffer)
            if (count < 0) break
            copied += count
            if (copied > expectedBytes) throw ModelIntegrityException()
            output.write(buffer, 0, count)
            digest.update(buffer, 0, count)
            progress(copied)
        }
        if (copied != expectedBytes || digest.digest().hex() != sha256) {
            throw ModelIntegrityException()
        }
        output.fd.sync()
    }
}
