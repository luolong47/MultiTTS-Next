package com.multitts.next.data

import com.multitts.next.model.EngineKey
import android.app.Application
import androidx.lifecycle.SavedStateHandle
import com.multitts.next.engine.CloudPreset
import com.multitts.next.engine.CloudVoice
import com.multitts.next.engine.HttpEngineDraft
import com.multitts.next.model.EngineInfo
import com.multitts.next.model.EngineKind
import com.multitts.next.model.VoicePack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, manifest = Config.NONE)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class EngineEditorTest {
    @Test
    fun cloudDraftIsAvailableToNewCollectorsWithoutEnteringSavedState() {
        val savedState = SavedStateHandle()
        val viewModel = MainViewModel(RuntimeEnvironment.getApplication(), savedState)
        viewModel.engineEditors.openCloudEditor(null)
        val initial = viewModel.engineEditors.state.value as EngineEditor.Cloud
        val changed = initial.copy(
            draft = initial.draft.copy(apiKeys = "dummy-key", name = "未保存草稿"),
            voiceInput = EngineEditor.VoiceInput(expanded = true, code = "draft-voice", name = "正在编辑"),
            remote = listOf(CloudVoice("remote", "远端音色")),
            selected = setOf("remote")
        )
        viewModel.engineEditors.editEngine(changed)
        assertSame(changed, viewModel.engineEditors.state.replayCache.single())
        assertFalse(savedState.keys().any { savedState.get<Any>(it).toString().contains("dummy-key") })
        viewModel.engineEditors.dismissEngineEditor()
        assertNull(viewModel.engineEditors.state.value)
        viewModel.engineEditors.openCloudEditor(null)
        viewModel.engineEditors.editEngine(changed)
        assertEquals(CloudPreset.OPENAI.draft(), (viewModel.engineEditors.state.value as EngineEditor.Cloud).draft)
    }

    @Test
    fun installedHttpAndCloudDraftsAreRetainedUntilTheirTargetIsRemoved() {
        val pack = VoicePack("pack", "Demo", "import", "yaml_zip", "packs/pack", 0)
        val http = EngineEditor.Http(pack.packId, "http", HttpEngineDraft("https://demo.test", "{}", "未保存"))
        val cloud = EngineEditor.Cloud(pack.packId, CloudPreset.OPENAI.draft())
        val engines = mapOf(
            EngineKey(pack.packId, "http") to EngineInfo("http", "HTTP", EngineKind.HTTP_PLUGIN, 1),
            EngineKey(pack.packId, "cloud_pack") to EngineInfo("cloud_pack", "Cloud", EngineKind.CLOUD_AI, 1)
        )
        for (editor in listOf(http, cloud)) {
            assertSame(editor, editor.retainIfInstalled(listOf(pack), engines))
            assertNull(editor.retainIfInstalled(emptyList(), engines))
            assertNull(editor.retainIfInstalled(listOf(pack), emptyMap()))
        }
    }
}
