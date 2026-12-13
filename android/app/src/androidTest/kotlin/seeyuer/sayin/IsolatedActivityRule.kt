package seeyuer.sayin

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.rules.ExternalResource
import java.io.FileInputStream

// Starting instrumentation removes an earlier activity. Open the isolated
// host from the active test process before MIUI handles the Compose rule.
class IsolatedActivityRule : ExternalResource() {
    override fun before() {
        val test = InstrumentationRegistry.getInstrumentation()
        val name = test.targetContext.packageName
        check(name == "seeyuer.sayin.imagetest")
        test.uiAutomation.executeShellCommand("am start -W -n $name/androidx.activity.ComponentActivity")
            .use { descriptor ->
                FileInputStream(descriptor.fileDescriptor).use { stream ->
                    check(stream.bufferedReader().readLines().any { it.trim() == "Status: ok" })
                }
            }
    }
}
