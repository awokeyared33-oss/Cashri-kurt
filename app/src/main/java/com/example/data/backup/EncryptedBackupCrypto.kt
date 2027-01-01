package com.example.data.backup

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Arrays
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Streaming PBKDF2-HMAC-SHA256 + AES-256-GCM encryption/decryption engine for independent
 * portable backups.
 *
 * Format versions:
 * - **v2 (default write format, [PortableBackupManifest.CHUNKED_AEAD_FORMAT_VERSION_V2]):**
 *   Chunked authenticated AEAD framing with bounded 64 KiB chunks. Each chunk uses a unique
 *   deterministic 12-byte IV derived from the random header base IV XORed with the 64-bit chunk
 *   sequence index, and authenticates `headerBytes (58) || chunkIndex (8) || isFinal (1) ||
 *   plaintextLen (4)` as AES-GCM AAD. During decryption, NO plaintext byte of any chunk is ever
 *   written to disk until that chunk's 128-bit GCM authentication tag succeeds. Reordered,
 *   duplicated, modified, truncated, or trailing chunks are rejected immediately.
 * - **v1 (legacy read-only compatibility, [PortableBackupManifest.LEGACY_FORMAT_VERSION_V1]):**
 *   Single-stream AES-256-GCM decryption retained strictly so existing v1 backups remain readable.
 *   Note: v1 verifies the full stream tag at `doFinal()`. New exports ALWAYS write v2.
 *
 * Durability and privacy notes:
 * - Staging files receive owner-only POSIX permissions where supported by the OS.
 * - Staging files are flushed and `fd.sync()`ed before returning.
 * - Note: logical file deletion cannot guarantee physical erasure on flash/SSD wear-leveled media.
 */
object EncryptedBackupCrypto {
  const val STREAM_BUFFER_BYTES = 16 * 1024
  const val CHUNK_PLAINTEXT_BYTES = 64 * 1024
  const val MAX_MANIFEST_BYTES = 1024 * 1024
  private const val GCM_TAG_BITS = 128
  private const val GCM_TAG_BYTES = 16
  private const val KEY_LENGTH_BITS = 256
  private const val KDF_ALGORITHM = "PBKDF2WithHmacSHA256"
  private const val CIPHER_ALGORITHM = "AES/GCM/NoPadding"

  private val secureRandom = SecureRandom()

  fun computeFileSha256AndSize(file: File): Pair<String, Long> {
    val digest = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(STREAM_BUFFER_BYTES)
    var totalBytes = 0L
    FileInputStream(file).use { input ->
      while (true) {
        val read = input.read(buffer)
        if (read == -1) break
        digest.update(buffer, 0, read)
        totalBytes += read
      }
    }
    val hex = digest.digest().joinToString("") { "%02x".format(it) }
    return hex to totalBytes
  }

  /**
   * Restricts [file] permissions to app-owner read/write on POSIX Android filesystems.
   */
  fun applyPrivateFilePermissions(file: File) {
    runCatching {
      file.setReadable(false, false)
      file.setWritable(false, false)
      file.setExecutable(false, false)
      file.setReadable(true, true)
      file.setWritable(true, true)
    }
  }

  /**
   * Streams an encrypted **v2 chunked AEAD** backup envelope containing [manifest] and [dbFile]
   * to [outputStream]. Returns total bytes written.
   */
  fun encryptToStream(
    manifest: PortableBackupManifest,
    dbFile: File,
    outputStream: OutputStream,
    passphrase: CharArray,
    iterations: Int = BackupEnvelopeHeader.DEFAULT_ITERATIONS,
    onProgress: ((bytesProcessed: Long, totalBytes: Long) -> Unit)? = null,
  ): Long {
    require(passphrase.isNotEmpty()) { "Passphrase must not be empty." }
    require(iterations in BackupEnvelopeHeader.MIN_ITERATIONS..BackupEnvelopeHeader.MAX_ITERATIONS) {
      "KDF iteration count out of safe bounds."
    }
    val targetManifestVersion = if (manifest.formatVersion == PortableBackupManifest.MULTIDB_ZIP_FORMAT_VERSION_V3) {
      PortableBackupManifest.MULTIDB_ZIP_FORMAT_VERSION_V3
    } else {
      PortableBackupManifest.CHUNKED_AEAD_FORMAT_VERSION_V2
    }
    val normalizedManifest = manifest.copy(formatVersion = targetManifestVersion)
    val manifestBytes = normalizedManifest.toJsonString().toByteArray(Charsets.UTF_8)
    require(manifestBytes.size <= MAX_MANIFEST_BYTES) { "Backup manifest exceeds safe limit." }

    val salt = ByteArray(BackupEnvelopeHeader.SALT_LENGTH_BYTES).also { secureRandom.nextBytes(it) }
    val baseIv = ByteArray(BackupEnvelopeHeader.IV_LENGTH_BYTES).also { secureRandom.nextBytes(it) }
    val header = BackupEnvelopeHeader(
      formatVersion = PortableBackupManifest.CHUNKED_AEAD_FORMAT_VERSION_V2,
      kdfId = BackupEnvelopeHeader.KDF_PBKDF2_HMAC_SHA256,
      iterations = iterations,
      salt = salt,
      iv = baseIv,
    )
    val headerBytes = encodeHeader(header)
    val keyBytes = deriveKey(passphrase, salt, iterations)
    val secretKey = SecretKeySpec(keyBytes, "AES")

    return try {
      val dos = DataOutputStream(outputStream)
      var totalWritten = 0L
      dos.write(headerBytes)
      totalWritten += headerBytes.size

      var chunkIndex = 0L
      fun writeAuthenticatedChunk(plain: ByteArray, length: Int, isFinal: Boolean) {
        val iv = deriveChunkIv(baseIv, chunkIndex)
        val aad = buildChunkAad(headerBytes, chunkIndex, isFinal, length)
        val cipher = Cipher.getInstance(CIPHER_ALGORITHM)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_BITS, iv))
        cipher.updateAAD(aad)
        val ciphertext = cipher.doFinal(plain, 0, length)
        dos.writeByte(if (isFinal) 1 else 0)
        dos.writeInt(ciphertext.size)
        dos.write(ciphertext)
        totalWritten += 1L + 4L + ciphertext.size
        chunkIndex++
      }

      // Chunk 0: manifest length (4) + manifest JSON + DB byte length (8).
      val totalDbBytes = dbFile.length()
      val prefixBuf = ByteArrayOutputStream(12 + manifestBytes.size)
      DataOutputStream(prefixBuf).use { pdos ->
        pdos.writeInt(manifestBytes.size)
        pdos.write(manifestBytes)
        pdos.writeLong(totalDbBytes)
      }
      val prefixBytes = prefixBuf.toByteArray()
      var prefixOffset = 0
      while (prefixOffset < prefixBytes.size) {
        val sliceLen = minOf(CHUNK_PLAINTEXT_BYTES, prefixBytes.size - prefixOffset)
        val slice = prefixBytes.copyOfRange(prefixOffset, prefixOffset + sliceLen)
        writeAuthenticatedChunk(slice, slice.size, isFinal = false)
        prefixOffset += sliceLen
      }

      // Subsequent chunks: raw SQLite DB file in bounded 64 KiB frames.
      var processed = 0L
      val readBuf = ByteArray(CHUNK_PLAINTEXT_BYTES)
      FileInputStream(dbFile).use { input ->
        while (true) {
          val read = input.read(readBuf)
          if (read == -1) break
          writeAuthenticatedChunk(readBuf, read, isFinal = false)
          processed += read
          onProgress?.invoke(processed, totalDbBytes)
        }
      }

      // Explicit zero-length final authenticated sentinel chunk so truncation is always detected.
      writeAuthenticatedChunk(ByteArray(0), 0, isFinal = true)
      dos.flush()
      totalWritten
    } finally {
      Arrays.fill(keyBytes, 0.toByte())
    }
  }

  /**
   * Decrypts and verifies either a v2 (chunked AEAD) or legacy v1 backup stream into
   * [stagingDbFile], syncing the output file descriptor before returning.
   *
   * For v2 backups, NO byte of any chunk is written to disk before its GCM tag is verified.
   */
  fun decryptToStagingFile(
    inputStream: InputStream,
    passphrase: CharArray,
    stagingDbFile: File,
    onProgress: ((bytesProcessed: Long, totalBytes: Long) -> Unit)? = null,
  ): PortableBackupManifest {
    if (passphrase.isEmpty()) {
      throw BackupAuthException("Backup passphrase is required.")
    }
    val headerBytes = ByteArray(BackupEnvelopeHeader.HEADER_LENGTH_BYTES)
    readFullyOrThrow(inputStream, headerBytes, "Backup header is truncated or invalid.")
    val header = decodeHeader(headerBytes)
    return when (header.formatVersion) {
      PortableBackupManifest.CHUNKED_AEAD_FORMAT_VERSION_V2 ->
        decryptChunkedV2ToStagingFile(header, headerBytes, inputStream, passphrase, stagingDbFile, onProgress)
      PortableBackupManifest.LEGACY_FORMAT_VERSION_V1 ->
        decryptLegacyV1ToStagingFile(header, headerBytes, inputStream, passphrase, stagingDbFile, onProgress)
      else -> throw BackupFormatException("Unsupported backup version: ${header.formatVersion}.")
    }
  }

  private fun decryptChunkedV2ToStagingFile(
    header: BackupEnvelopeHeader,
    headerBytes: ByteArray,
    inputStream: InputStream,
    passphrase: CharArray,
    stagingDbFile: File,
    onProgress: ((bytesProcessed: Long, totalBytes: Long) -> Unit)?,
  ): PortableBackupManifest {
    val keyBytes = deriveKey(passphrase, header.salt, header.iterations)
    val secretKey = SecretKeySpec(keyBytes, "AES")
    val shaDigest = MessageDigest.getInstance("SHA-256")
    val maxCipherChunkBytes = CHUNK_PLAINTEXT_BYTES + GCM_TAG_BYTES
    var stagingCreated = false
    var fileOut: FileOutputStream? = null

    return try {
      val dis = DataInputStream(inputStream)
      var chunkIndex = 0L
      var seenFinal = false
      val pendingPrefix = ByteArrayOutputStream(STREAM_BUFFER_BYTES)
      var manifest: PortableBackupManifest? = null
      var expectedDbBytes = -1L
      var dbBytesWritten = 0L

      while (!seenFinal) {
        val flagByte = dis.read()
        if (flagByte == -1) {
          throw BackupFormatException("Backup file is incomplete or truncated.")
        }
        val isFinal = when (flagByte) {
          0 -> false
          1 -> true
          else -> throw BackupFormatException("Backup chunk framing flag is invalid.")
        }
        val cipherLen = try {
          dis.readInt()
        } catch (e: EOFException) {
          throw BackupFormatException("Backup file is incomplete or truncated.", e)
        }
        if (cipherLen < GCM_TAG_BYTES || cipherLen > maxCipherChunkBytes) {
          throw BackupFormatException("Backup chunk length is out of safe bounds.")
        }
        val cipherBytes = ByteArray(cipherLen)
        readFullyOrThrow(dis, cipherBytes, "Backup file is incomplete or truncated.")

        val expectedPlainLen = cipherLen - GCM_TAG_BYTES
        val iv = deriveChunkIv(header.iv, chunkIndex)
        val aad = buildChunkAad(headerBytes, chunkIndex, isFinal, expectedPlainLen)
        val cipher = Cipher.getInstance(CIPHER_ALGORITHM)
        cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_BITS, iv))
        cipher.updateAAD(aad)

        // CRITICAL: Authenticate entire chunk BEFORE releasing any plaintext bytes to disk.
        val plain = try {
          cipher.doFinal(cipherBytes)
        } catch (e: AEADBadTagException) {
          throw BackupAuthException(
            "Unable to unlock backup. Check the passphrase or verify the file is intact.",
            e,
          )
        }
        chunkIndex++

        if (isFinal) {
          if (plain.isNotEmpty()) {
            throw BackupFormatException("Backup final marker chunk contains unexpected payload.")
          }
          seenFinal = true
          continue
        }

        if (manifest == null) {
          pendingPrefix.write(plain)
          val bytes = pendingPrefix.toByteArray()
          if (bytes.size >= 4) {
            val pdis = DataInputStream(ByteArrayInputStream(bytes))
            val manifestLen = pdis.readInt()
            if (manifestLen <= 0 || manifestLen > MAX_MANIFEST_BYTES) {
              throw BackupFormatException("Backup manifest metadata is invalid.")
            }
            val neededPrefix = 4 + manifestLen + 8
            if (bytes.size >= neededPrefix) {
              val manifestBytes = ByteArray(manifestLen)
              pdis.readFully(manifestBytes)
              val parsedManifest = try {
                PortableBackupManifest.fromJsonString(String(manifestBytes, Charsets.UTF_8))
              } catch (_: Exception) {
                throw BackupFormatException("Backup manifest could not be parsed.")
              }
              if (parsedManifest.formatVersion != PortableBackupManifest.CHUNKED_AEAD_FORMAT_VERSION_V2 &&
                parsedManifest.formatVersion != PortableBackupManifest.MULTIDB_ZIP_FORMAT_VERSION_V3
              ) {
                throw BackupFormatException(
                  "Backup manifest format version (${parsedManifest.formatVersion}) does not match v2/v3 envelope.",
                )
              }
              val declaredDbLen = pdis.readLong()
              if (declaredDbLen <= 0L || declaredDbLen != parsedManifest.dbSizeBytes) {
                throw BackupFormatException("Backup database length does not match manifest.")
              }
              manifest = parsedManifest
              expectedDbBytes = declaredDbLen
              stagingDbFile.parentFile?.mkdirs()
              val out = FileOutputStream(stagingDbFile)
              applyPrivateFilePermissions(stagingDbFile)
              fileOut = out
              stagingCreated = true

              val remainderStart = neededPrefix
              val remainderLen = bytes.size - remainderStart
              if (remainderLen > 0) {
                if (dbBytesWritten + remainderLen > expectedDbBytes) {
                  throw BackupFormatException("Backup contains unexpected trailing data.")
                }
                out.write(bytes, remainderStart, remainderLen)
                shaDigest.update(bytes, remainderStart, remainderLen)
                dbBytesWritten += remainderLen
                onProgress?.invoke(dbBytesWritten, expectedDbBytes)
              }
              pendingPrefix.reset()
            }
          }
        } else {
          if (dbBytesWritten + plain.size > expectedDbBytes) {
            throw BackupFormatException("Backup contains unexpected trailing data.")
          }
          fileOut!!.write(plain)
          shaDigest.update(plain)
          dbBytesWritten += plain.size
          onProgress?.invoke(dbBytesWritten, expectedDbBytes)
        }
      }

      // Reject any unauthenticated trailing bytes appended after the final sentinel chunk.
      if (dis.read() != -1) {
        throw BackupFormatException("Backup contains unexpected trailing data after completion.")
      }

      fileOut?.let { out ->
        out.flush()
        out.fd.sync()
      }

      val resolvedManifest = manifest
        ?: throw BackupFormatException("Backup ended before manifest could be read.")
      if (dbBytesWritten != expectedDbBytes) {
        throw BackupFormatException("Backup file is incomplete or truncated.")
      }
      val actualSha256 = shaDigest.digest().joinToString("") { "%02x".format(it) }
      if (!actualSha256.equals(resolvedManifest.dbSha256, ignoreCase = true)) {
        throw BackupFormatException("Backup database checksum mismatch.")
      }
      resolvedManifest
    } catch (t: Throwable) {
      runCatching { fileOut?.close() }
      fileOut = null
      if (stagingCreated) {
        runCatching { stagingDbFile.delete() }
      }
      throw t
    } finally {
      runCatching { fileOut?.close() }
      Arrays.fill(keyBytes, 0.toByte())
    }
  }

  /**
   * Legacy v1 single-stream decryption retained solely to read pre-v2 backups.
   * New backups are always created using v2 chunked AEAD framing.
   */
  private fun decryptLegacyV1ToStagingFile(
    header: BackupEnvelopeHeader,
    headerBytes: ByteArray,
    inputStream: InputStream,
    passphrase: CharArray,
    stagingDbFile: File,
    onProgress: ((bytesProcessed: Long, totalBytes: Long) -> Unit)?,
  ): PortableBackupManifest {
    val keyBytes = deriveKey(passphrase, header.salt, header.iterations)
    val shaDigest = MessageDigest.getInstance("SHA-256")
    var stagingCreated = false
    return try {
      val cipher = Cipher.getInstance(CIPHER_ALGORITHM)
      cipher.init(
        Cipher.DECRYPT_MODE,
        SecretKeySpec(keyBytes, "AES"),
        GCMParameterSpec(GCM_TAG_BITS, header.iv),
      )
      cipher.updateAAD(headerBytes)

      val inBuf = ByteArray(STREAM_BUFFER_BYTES)
      val pendingPlain = ByteArrayOutputStream(STREAM_BUFFER_BYTES)
      var manifest: PortableBackupManifest? = null
      var expectedDbBytes = -1L
      var dbBytesWritten = 0L
      var fileOut: FileOutputStream? = null

      fun processPlainChunk(plain: ByteArray) {
        if (plain.isEmpty()) return
        if (manifest == null) {
          pendingPlain.write(plain)
          val bytes = pendingPlain.toByteArray()
          if (bytes.size >= 4) {
            val dis = DataInputStream(ByteArrayInputStream(bytes))
            val manifestLen = dis.readInt()
            if (manifestLen <= 0 || manifestLen > MAX_MANIFEST_BYTES) {
              throw BackupFormatException("Backup manifest metadata is invalid.")
            }
            val neededPrefix = 4 + manifestLen + 8
            if (bytes.size >= neededPrefix) {
              val manifestBytes = ByteArray(manifestLen)
              dis.readFully(manifestBytes)
              val parsedManifest = try {
                PortableBackupManifest.fromJsonString(String(manifestBytes, Charsets.UTF_8))
              } catch (_: Exception) {
                throw BackupFormatException("Backup manifest could not be parsed.")
              }
              if (parsedManifest.formatVersion != PortableBackupManifest.LEGACY_FORMAT_VERSION_V1) {
                throw BackupFormatException(
                  "Backup manifest format version (${parsedManifest.formatVersion}) does not match v1 envelope.",
                )
              }
              val declaredDbLen = dis.readLong()
              if (declaredDbLen <= 0L || declaredDbLen != parsedManifest.dbSizeBytes) {
                throw BackupFormatException("Backup database length does not match manifest.")
              }
              manifest = parsedManifest
              expectedDbBytes = declaredDbLen
              stagingDbFile.parentFile?.mkdirs()
              val out = FileOutputStream(stagingDbFile)
              applyPrivateFilePermissions(stagingDbFile)
              fileOut = out
              stagingCreated = true

              val remainderStart = neededPrefix
              val remainderLen = bytes.size - remainderStart
              if (remainderLen > 0) {
                if (dbBytesWritten + remainderLen > expectedDbBytes) {
                  throw BackupFormatException("Backup contains unexpected trailing data.")
                }
                out.write(bytes, remainderStart, remainderLen)
                shaDigest.update(bytes, remainderStart, remainderLen)
                dbBytesWritten += remainderLen
                onProgress?.invoke(dbBytesWritten, expectedDbBytes)
              }
              pendingPlain.reset()
            }
          }
        } else {
          if (dbBytesWritten + plain.size > expectedDbBytes) {
            throw BackupFormatException("Backup contains unexpected trailing data.")
          }
          fileOut!!.write(plain)
          shaDigest.update(plain)
          dbBytesWritten += plain.size
          onProgress?.invoke(dbBytesWritten, expectedDbBytes)
        }
      }

      try {
        while (true) {
          val read = inputStream.read(inBuf)
          if (read == -1) break
          val plain = cipher.update(inBuf, 0, read)
          if (plain != null && plain.isNotEmpty()) {
            processPlainChunk(plain)
          }
        }
        val finalPlain = try {
          cipher.doFinal()
        } catch (e: AEADBadTagException) {
          throw BackupAuthException(
            "Unable to decrypt backup. Check your passphrase or verify the file is intact.",
            e,
          )
        }
        if (finalPlain != null && finalPlain.isNotEmpty()) {
          processPlainChunk(finalPlain)
        }
        fileOut?.let { out ->
          out.flush()
          out.fd.sync()
        }
      } finally {
        runCatching { fileOut?.close() }
      }

      val resolvedManifest = manifest
        ?: throw BackupFormatException("Backup ended before manifest could be read.")
      if (dbBytesWritten != expectedDbBytes) {
        throw BackupFormatException("Backup file is incomplete or truncated.")
      }
      val actualSha256 = shaDigest.digest().joinToString("") { "%02x".format(it) }
      if (!actualSha256.equals(resolvedManifest.dbSha256, ignoreCase = true)) {
        throw BackupFormatException("Backup database checksum mismatch.")
      }
      resolvedManifest
    } catch (t: Throwable) {
      if (stagingCreated) {
        runCatching { stagingDbFile.delete() }
      }
      throw t
    } finally {
      Arrays.fill(keyBytes, 0.toByte())
    }
  }

  /**
   * Removes interrupted staging files created during prior crashed verify/decrypt/export runs.
   * Never touches rollback copies (`*.bak`), recovery markers, or files protected by
   * [com.example.data.local.DatabaseRecoveryGate].
   */
  fun cleanupInterruptedStagingFiles(
    stagingDir: File,
    isProtected: (File) -> Boolean = { false },
  ): Int {
    if (!stagingDir.exists() || !stagingDir.isDirectory) return 0
    var deleted = 0
    val files = stagingDir.listFiles() ?: return 0
    for (file in files) {
      if (!file.isFile) continue
      if (isProtected(file)) continue
      val name = file.name
      val isInterruptedStaging = name.endsWith(".staging") ||
        (name.startsWith("export_snapshot_") && name.endsWith(".db.tmp"))
      if (isInterruptedStaging && runCatching { file.delete() }.getOrDefault(false)) {
        deleted++
      }
    }
    return deleted
  }

  internal fun deriveChunkIv(baseIv: ByteArray, chunkIndex: Long): ByteArray {
    val iv = baseIv.copyOf()
    // XOR 64-bit big-endian sequence counter into the trailing 8 bytes of the 12-byte GCM nonce.
    for (i in 0 until 8) {
      val shift = (7 - i) * 8
      iv[4 + i] = (iv[4 + i].toInt() xor ((chunkIndex ushr shift).toInt() and 0xFF)).toByte()
    }
    return iv
  }

  private fun buildChunkAad(
    headerBytes: ByteArray,
    chunkIndex: Long,
    isFinal: Boolean,
    plaintextLen: Int,
  ): ByteArray {
    val baos = ByteArrayOutputStream(headerBytes.size + 13)
    DataOutputStream(baos).use { dos ->
      dos.write(headerBytes)
      dos.writeLong(chunkIndex)
      dos.writeByte(if (isFinal) 1 else 0)
      dos.writeInt(plaintextLen)
    }
    return baos.toByteArray()
  }

  internal fun encodeHeader(header: BackupEnvelopeHeader): ByteArray {
    val baos = ByteArrayOutputStream(BackupEnvelopeHeader.HEADER_LENGTH_BYTES)
    DataOutputStream(baos).use { dos ->
      dos.write(BackupEnvelopeHeader.MAGIC)
      dos.writeShort(header.formatVersion)
      dos.writeInt(header.kdfId)
      dos.writeInt(header.iterations)
      dos.write(header.salt)
      dos.write(header.iv)
    }
    return baos.toByteArray()
  }

  internal fun decodeHeader(bytes: ByteArray): BackupEnvelopeHeader {
    if (bytes.size != BackupEnvelopeHeader.HEADER_LENGTH_BYTES) {
      throw BackupFormatException("Backup header length is invalid.")
    }
    DataInputStream(ByteArrayInputStream(bytes)).use { dis ->
      val magic = ByteArray(4)
      dis.readFully(magic)
      if (!magic.contentEquals(BackupEnvelopeHeader.MAGIC)) {
        throw BackupFormatException("Selected file is not a Kurt & Jambo encrypted backup.")
      }
      val formatVersion = dis.readUnsignedShort()
      if (formatVersion != PortableBackupManifest.LEGACY_FORMAT_VERSION_V1 &&
        formatVersion != PortableBackupManifest.CHUNKED_AEAD_FORMAT_VERSION_V2
      ) {
        throw BackupFormatException("Unsupported backup version: $formatVersion.")
      }
      val kdfId = dis.readInt()
      if (kdfId != BackupEnvelopeHeader.KDF_PBKDF2_HMAC_SHA256) {
        throw BackupFormatException("Unsupported backup encryption scheme.")
      }
      val iterations = dis.readInt()
      if (iterations !in BackupEnvelopeHeader.MIN_ITERATIONS..BackupEnvelopeHeader.MAX_ITERATIONS) {
        throw BackupFormatException("Backup encryption parameters are out of safe range.")
      }
      val salt = ByteArray(BackupEnvelopeHeader.SALT_LENGTH_BYTES)
      dis.readFully(salt)
      val iv = ByteArray(BackupEnvelopeHeader.IV_LENGTH_BYTES)
      dis.readFully(iv)
      return BackupEnvelopeHeader(
        formatVersion = formatVersion,
        kdfId = kdfId,
        iterations = iterations,
        salt = salt,
        iv = iv,
      )
    }
  }

  private fun deriveKey(passphrase: CharArray, salt: ByteArray, iterations: Int): ByteArray {
    val spec = PBEKeySpec(passphrase, salt, iterations, KEY_LENGTH_BITS)
    return try {
      val factory = SecretKeyFactory.getInstance(KDF_ALGORITHM)
      factory.generateSecret(spec).encoded
        ?: throw IllegalStateException("Key derivation returned empty key.")
    } finally {
      spec.clearPassword()
    }
  }

  private fun readFullyOrThrow(input: InputStream, target: ByteArray, message: String) {
    var offset = 0
    while (offset < target.size) {
      val read = input.read(target, offset, target.size - offset)
      if (read == -1) throw BackupFormatException(message, EOFException(message))
      offset += read
    }
  }
}

class BackupFormatException(message: String, cause: Throwable? = null) : Exception(message, cause)
class BackupAuthException(message: String, cause: Throwable? = null) : Exception(message, cause)
