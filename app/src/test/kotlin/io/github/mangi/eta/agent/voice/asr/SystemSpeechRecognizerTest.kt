package io.github.mangi.eta.agent.voice.asr

import android.app.Application
import android.content.ComponentName
import android.content.pm.ApplicationInfo
import android.content.pm.ResolveInfo
import android.content.pm.ServiceInfo
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import io.github.mangi.eta.agent.voice.EtaRecognitionService
import org.junit.Assert.assertEquals

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SystemSpeechRecognizerTest {
    private fun service(
        packageName: String,
        name: String,
        permission: String? = null,
        exported: Boolean = true,
    ) = ResolveInfo().apply {
        serviceInfo = ServiceInfo().apply {
            this.packageName = packageName
            this.name = name
            this.permission = permission
            this.exported = exported
            this.enabled = true
            applicationInfo = ApplicationInfo().apply { enabled = true }
        }
    }

    @Test fun configuredRecognitionServiceCanOmitBindPermission() {
        val configured = ComponentName("com.google.android.tts", "GoogleTTSRecognitionService")
        assertEquals(
            configured,
            SystemSpeechRecognizer.selectExternalService(
                listOf(service(configured.packageName, configured.className)),
                "io.github.mangi.eta",
                configured,
            ),
        )
    }

    @Test fun unconfiguredServiceWithoutBindPermissionIsNotSelected() {
        assertNull(
            SystemSpeechRecognizer.selectExternalService(
                listOf(service("third.party", "Recognizer")),
                "io.github.mangi.eta",
                null,
            ),
        )
    }

    @Test fun unexportedAndSelfRecognitionServicesAreExcluded() {
        val configured = ComponentName("third.party", "Hidden")
        assertNull(
            SystemSpeechRecognizer.selectExternalService(
                listOf(
                    service("third.party", "Hidden", exported = false),
                    service("io.github.mangi.eta", "EtaRecognitionService", permission = SystemSpeechRecognizer.BIND_RECOGNITION_SERVICE),
                ),
                "io.github.mangi.eta",
                configured,
            ),
        )
    }

    @Test fun bindRecognitionServiceConstantMatchesPlatformValue() {
        // vivo Android 15 framework 与 AOSP 一致：识别服务绑定权限为 BIND_RECOGNITION_SERVICE。
        assertEquals("android.permission.BIND_RECOGNITION_SERVICE", SystemSpeechRecognizer.BIND_RECOGNITION_SERVICE)
    }

    @Test fun knownVivoPlaceholderIsSkippedOnlyForInspectedVersion() {
        val component = ComponentName("com.vivo.ai.copilot", "com.vivo.ai.copilot.framework.wakeup.CopilotRecognitionService")
        assertEquals(true, SystemSpeechRecognizer.isKnownStub(component, 7050103L))
        assertEquals(false, SystemSpeechRecognizer.isKnownStub(component, 7050104L))
        assertEquals(false, SystemSpeechRecognizer.isKnownStub(component, null))
        assertEquals(false, SystemSpeechRecognizer.isKnownStub(ComponentName("other", component.className), 7050103L))
    }

    @Test fun serviceOrderingKeepsExplicitlyConfiguredComponentFirst() {
        val configured = ComponentName("third.party", "Configured")
        val system = service("android.speech", "System", permission = SystemSpeechRecognizer.BIND_RECOGNITION_SERVICE).apply {
            serviceInfo.applicationInfo.flags = ApplicationInfo.FLAG_SYSTEM
        }
        assertEquals(configured, SystemSpeechRecognizer.resolveExternalServiceOrder(
            listOf(system, service(configured.packageName, configured.className, permission = SystemSpeechRecognizer.BIND_RECOGNITION_SERVICE)),
            "io.github.mangi.eta", configured,
        ).first())
    }

    @Test fun noDefaultRecognitionServiceDoesNotSelectArbitraryInstalledService() {
        assertNull(SystemSpeechRecognizer.resolveExternalServiceOrder(
            listOf(service("com.vivo.ai.copilot", "CopilotRecognitionService", permission = SystemSpeechRecognizer.BIND_RECOGNITION_SERVICE)),
            "io.github.mangi.eta", null,
        ).firstOrNull())
    }

    @Test fun configuredServiceCanBeSelectedWithoutPermissionWhenExplicit() {
        val component = ComponentName("com.google.android.tts", "GoogleTTSRecognitionService")
        assertEquals(component, SystemSpeechRecognizer.selectExternalService(
            listOf(service(component.packageName, component.className)), "io.github.mangi.eta", component,
        ))
    }
}
