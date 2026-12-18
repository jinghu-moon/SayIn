package seeyuer.sayin.models

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import seeyuer.sayin.translation.TranslationCatalog

@RunWith(AndroidJUnit4::class)
class ReferenceModelStorageInstrumentedTest {
    @Test
    fun importingAfterBrokenReferencePublishesOnlyToPrivateStorage() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(context.packageName == "seeyuer.sayin.imagetest")
        val source = kotlin.io.path.createTempDirectory(context.cacheDir.toPath(), "refinement-source").toFile()
        val correct = "fixture-weight".encodeToByteArray()
        val file = File(source, "test.gguf").apply { writeBytes(correct) }
        val sha = MessageDigest.getInstance("SHA-256").digest(correct).joinToString("") { "%02x".format(it) }
        val storage = LocalModelStorage(context, LocalModelCatalog(context, TranslationCatalog.read(context), true))
        val model = LocalModel("refinement-copy-fixture", ModelCategory.Refinement, "Fixture", "TEST",
            listOf(ModelFile(file.name, correct.size.toLong(), sha)), null, null)
        val candidate = ModelCandidate(model, mapOf(file.name to Uri.fromFile(file)), sourceDirectory = source)
        try {
            storage.delete(model)
            storage.reference(candidate, {}, {})
            assertEquals(source, storage.directory(model))
            val backup = File(source, "renamed.gguf")
            assertTrue(file.renameTo(backup))
            val replacement = candidate.copy(documents = mapOf(file.name to Uri.fromFile(backup)))
            storage.install(replacement, {}, {})
            assertFalse(storage.isReference(model))
            assertEquals(file.name, storage.directory(model).resolve(file.name).name)
            assertTrue(storage.directory(model).resolve(file.name).readBytes().contentEquals(correct))
            storage.delete(model)
            assertTrue(backup.readBytes().contentEquals(correct))
        } finally {
            storage.delete(model)
            source.deleteRecursively()
        }
    }

    @Test
    fun actualExternalModelDirectoryCanBeReferenced() = runBlocking {
        val source = File("/sdcard/0-store/model/ASR/qwen-06")
        org.junit.Assume.assumeTrue("external model directory is not available", source.isDirectory)
        val file = File(source, "conv_frontend.onnx")
        org.junit.Assume.assumeTrue("external model file is not readable", file.isFile && file.canRead())
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(1024 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count <= 0) break
                digest.update(buffer, 0, count)
            }
        }
        val sha = digest.digest().joinToString("") { "%02x".format(it) }
        val model = LocalModel(
            id = "reference-external-probe",
            category = ModelCategory.Recognition,
            name = "Reference external probe",
            precision = "TEST",
            files = listOf(ModelFile("conv_frontend.onnx", file.length(), sha)),
            huggingFacePath = null,
            modelScopePath = null,
        )
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val storage = LocalModelStorage(context, LocalModelCatalog(context, TranslationCatalog.read(context)))
        val candidate = ModelCandidate(model, emptyMap(), sourceDirectory = source)
        try {
            storage.reference(candidate, onPublishing = {}, progress = {})
            assertTrue(storage.isReference(model))
            assertEquals(source, storage.directory(model))
        } finally {
            storage.delete(model)
        }
    }
}
