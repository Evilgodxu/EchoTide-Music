package com.yichao.evilgodxu.feature.settings

import com.yichao.evilgodxu.core.model.uiplugin.UiInstalledPlugin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class UiPluginSettingsViewModelTest {

    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() = Dispatchers.setMain(dispatcher)

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun meta(id: String, name: String) = UiInstalledPlugin(
        id = id, name = name, version = "1.0.0", author = "A", license = "GPL-3.0",
        contentHash = "hash-$id", sizeBytes = 1024L, installedAtMs = 1L,
    )

    private fun viewModel(env: FakeSettingsEnvironment): SettingsViewModel =
        SettingsViewModel(FakeSettingsRepository(), env)

    @Test
    fun `第三方界面导入启用删除与许可读取状态转移`() = runTest(dispatcher) {
        val env = FakeSettingsEnvironment()
        val vm = viewModel(env)

        vm.openPage(SettingsPage.UI_PLUGIN)
        assertEquals(SettingsPage.UI_PLUGIN, vm.uiState.value.page)

        env.uiPluginImportError = "包哈希不匹配"
        vm.importUiPluginUri("content://docs/a.etui")
        advanceUntilIdle()
        assertEquals("包哈希不匹配", vm.uiState.value.uiPluginMessage)
        assertTrue(vm.uiState.value.uiPluginMessageFailed)
        assertFalse(vm.uiState.value.uiPluginBusy)

        env.uiPluginImportError = null
        vm.importUiPluginUrl("https://example.com/theme.etui")
        advanceUntilIdle()
        assertTrue(vm.uiState.value.uiPluginMessageSuccess)
        assertEquals(listOf("content://docs/a.etui"), env.uiPluginUriImports)

        val installed = listOf(meta("p1", "纸面"))
        env.setUiPlugins(installed, "p1")
        advanceUntilIdle()
        assertEquals("p1", vm.uiState.value.activeUiPluginId)

        vm.selectUiPlugin("")
        advanceUntilIdle()
        assertEquals("", vm.uiState.value.activeUiPluginId)
        assertEquals(listOf(""), env.uiPluginActivations)

        env.licenseTextsResult = mapOf("licenses/gpl.txt" to "license body")
        vm.openUiPluginLicense("p1")
        advanceUntilIdle()
        assertEquals("纸面", vm.uiState.value.uiPluginLicenseTitle)
        assertEquals("license body", vm.uiState.value.uiPluginLicenseTexts["licenses/gpl.txt"])

        vm.removeUiPlugin("p1")
        advanceUntilIdle()
        assertEquals(listOf("p1"), env.uiPluginRemovals)
        assertTrue(vm.uiState.value.uiPlugins.isEmpty())
        assertEquals(null, vm.uiState.value.uiPluginLicenseTitle)
    }
}
