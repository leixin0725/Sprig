package com.sprig.ui;

import com.sprig.domain.AppSettings;
import com.sprig.domain.ModelProviderPreset;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class SettingsDialogVisionTest {

    @Test
    void visionOptionsMapToNullableCapabilityAndBack() {
        assertEquals("自动判断（按模型名）", SettingsDialog.VisionOption.AUTO.toString());
        assertEquals("支持图片输入", SettingsDialog.VisionOption.SUPPORTED.toString());
        assertEquals("不支持图片输入", SettingsDialog.VisionOption.UNSUPPORTED.toString());
        assertNull(SettingsDialog.VisionOption.AUTO.value());
        assertEquals(Boolean.TRUE, SettingsDialog.VisionOption.SUPPORTED.value());
        assertEquals(Boolean.FALSE, SettingsDialog.VisionOption.UNSUPPORTED.value());
        assertSame(SettingsDialog.VisionOption.AUTO, SettingsDialog.VisionOption.from(null));
        assertSame(SettingsDialog.VisionOption.SUPPORTED, SettingsDialog.VisionOption.from(Boolean.TRUE));
        assertSame(SettingsDialog.VisionOption.UNSUPPORTED, SettingsDialog.VisionOption.from(Boolean.FALSE));
    }

    @Test
    void capabilityRoundTripsThroughSettingsWhilePreservingModelFields() {
        for (Boolean explicit : new Boolean[]{null, Boolean.TRUE, Boolean.FALSE}) {
            var settings = new AppSettings(ModelProviderPreset.DEEPSEEK, "https://api.example.com", "deepseek-chat",
                    "secret", 64000, explicit, 12);
            var option = SettingsDialog.VisionOption.from(settings.visionCapable());
            var restored = new AppSettings(settings.provider(), settings.baseUrl(), settings.modelId(), settings.apiKey(),
                    settings.contextWindowOverride(), option.value(), settings.maxToolRounds());
            assertEquals(settings, restored);
            assertEquals(explicit, restored.visionCapable());
            assertEquals(64000, restored.contextWindowOverride());
            assertEquals(12, restored.maxToolRounds());
        }
    }

    @Test
    void autoVisionFollowsModelNameButExplicitChoiceWins() {
        var autoDeepSeek = new AppSettings(ModelProviderPreset.DEEPSEEK, "", "deepseek-chat", "",
                0, null);
        assertFalse(autoDeepSeek.supportsVision());
        var autoQwen = new AppSettings(ModelProviderPreset.QWEN, "", "qwen-vl-max", "",
                0, null);
        assertTrue(autoQwen.supportsVision());
        assertTrue(autoDeepSeek.withVision(Boolean.TRUE).supportsVision());
        assertFalse(autoQwen.withVision(Boolean.FALSE).supportsVision());
    }
}
