package com.sprig.ui;

import com.sprig.application.SettingsService;
import com.sprig.domain.ModelCatalog;
import com.sprig.domain.ModelCatalog.Profile;
import com.sprig.domain.AppSettings;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import javafx.scene.layout.VBox;
import com.sprig.domain.AppTheme;
import com.sprig.domain.ModelProviderPreset;
import javafx.event.ActionEvent;
import javafx.geometry.Insets;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.PasswordField;
import javafx.scene.control.TextField;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.StackPane;
import javafx.util.StringConverter;

import java.util.Objects;
import java.util.function.IntConsumer;

/**
 * 应用设置弹窗：配置模型提供商、Base URL、模型名称、API Key 与全窗口主题。
 */
public final class SettingsDialog extends Dialog<ModelCatalog> {

    /** 视觉能力开关：自动按模型名判断，或由用户显式覆盖。 */
    enum VisionOption {
        AUTO("自动判断（按模型名）", null),
        SUPPORTED("支持图片输入", Boolean.TRUE),
        UNSUPPORTED("不支持图片输入", Boolean.FALSE);

        private final String label;
        private final Boolean value;

        VisionOption(String label, Boolean value) {
            this.label = label;
            this.value = value;
        }

        Boolean value() { return value; }

        static VisionOption from(Boolean value) {
            if (value == null) return AUTO;
            return value ? SUPPORTED : UNSUPPORTED;
        }

        @Override public String toString() { return label; }
    }

    private final ComboBox<ModelProviderPreset> cmbProvider = new ComboBox<>();
    private final TextField txtBaseUrl = new TextField();
    private final TextField txtModelId = new TextField();
    private final TextField txtToolRounds = new TextField();
    private final TextField txtWindow = new TextField();
    private final PasswordField txtApiKeyHidden = new PasswordField();
    private final TextField txtApiKeyVisible = new TextField();
    private final CheckBox chkShowApiKey = new CheckBox("显示");
    private final Label lblKeyHint = new Label();
    private final ComboBox<AppTheme> cmbTheme = new ComboBox<>();
    private final ComboBox<Integer> cmbZoom = new ComboBox<>();
    private final ComboBox<VisionOption> cmbVision = new ComboBox<>();
    private final ThemeManager themeManager;

    private final ModelCatalog original;
    private final List<Profile> profiles;
    private final ComboBox<Profile> choices = new ComboBox<>();
    private final TextField name = new TextField();
    private final Button add = new Button("新增");
    private final Button remove = new Button("删除");
    private final Button makeDefault = new Button("设为全局默认");
    private String defaultId;
    private int active;
    private boolean loading;

    public SettingsDialog(SettingsService service, ThemeManager themeManager, IntConsumer previewZoom) {
        original = service.catalog();
        profiles = new ArrayList<>(original.profiles());
        defaultId = original.defaultId();
        AppSettings current = original.effective(null).settings();
        this.themeManager = Objects.requireNonNull(themeManager, "themeManager must not be null");

        setTitle("Sprig 设置");
        setHeaderText("模型提供商与界面外观设置");
        getDialogPane().getButtonTypes().addAll(ButtonType.OK, ButtonType.CANCEL);
        this.themeManager.styleDialog(this);

        initControls(current);
        bindEvents();
        display(profiles.indexOf(original.effective(null)));
        cmbZoom.valueProperty().addListener((obs, previous, value) -> {
            if (value != null) previewZoom.accept(value);
        });
        setOnHidden(event -> {
            if (getResult() == null) {
                this.themeManager.setTheme(current.theme());
                previewZoom.accept(current.zoomPercent());
            }
        });

        Button okButton = (Button) getDialogPane().lookupButton(ButtonType.OK);
        okButton.setText("保存");
        okButton.getStyleClass().add("primary-button");
        okButton.addEventFilter(ActionEvent.ACTION, event -> {
            String error = validateInputs();
            if (error != null) {
                event.consume();
                Alert alert = new Alert(Alert.AlertType.WARNING, error, ButtonType.OK);
                alert.setTitle("设置校验");
                alert.setHeaderText(null);
                this.themeManager.styleDialog(alert);
                alert.showAndWait();
            }
        });

        setResultConverter(buttonType -> buttonType == ButtonType.OK ? buildCatalog() : null);
    }

    private void initControls(AppSettings current) {
        cmbProvider.getItems().setAll(ModelProviderPreset.values());
        cmbProvider.setConverter(new StringConverter<>() {
            @Override
            public String toString(ModelProviderPreset preset) {
                return preset == null ? "" : preset.displayName();
            }

            @Override
            public ModelProviderPreset fromString(String s) {
                return null;
            }
        });
        cmbProvider.setMaxWidth(Double.MAX_VALUE);
        cmbProvider.setValue(current.provider());

        txtBaseUrl.setText(current.effectiveBaseUrl());
        txtBaseUrl.setPromptText("例如 https://api.deepseek.com");

        txtModelId.setText(current.effectiveModelId());
        txtModelId.setPromptText("例如 deepseek-chat");

        txtWindow.setPromptText("留空自动识别，或输入 Token 数");
        if (current.contextWindowOverride() > 0) {
            txtWindow.setText(Integer.toString(current.contextWindowOverride()));
        }

        txtApiKeyHidden.setText(current.apiKey());
        txtApiKeyVisible.setText(current.apiKey());
        txtApiKeyHidden.setPromptText("输入 API Key（留空则尝试读取环境变量）");
        txtApiKeyVisible.setPromptText("输入 API Key（留空则尝试读取环境变量）");
        txtApiKeyVisible.textProperty().bindBidirectional(txtApiKeyHidden.textProperty());
        txtApiKeyVisible.setVisible(false);
        txtApiKeyVisible.setManaged(false);

        StackPane keyInputStack = new StackPane(txtApiKeyHidden, txtApiKeyVisible);
        HBox.setHgrow(keyInputStack, Priority.ALWAYS);
        HBox keyRow = new HBox(8, keyInputStack, chkShowApiKey);

        lblKeyHint.getStyleClass().add("muted-label");
        lblKeyHint.setWrapText(true);
        updateKeyHint(current.provider(), current.apiKey());

        cmbTheme.getItems().setAll(AppTheme.values());
        cmbTheme.setConverter(new StringConverter<>() {
            @Override
            public String toString(AppTheme theme) {
                return theme == null ? "" : theme.displayName();
            }

            @Override
            public AppTheme fromString(String s) {
                return null;
            }
        });
        cmbTheme.setMaxWidth(Double.MAX_VALUE);
        cmbTheme.setValue(current.theme());

        cmbZoom.getItems().setAll(80, 90, 100, 110, 125, 150);
        cmbZoom.setConverter(new StringConverter<>() {
            @Override public String toString(Integer value) { return value == null ? "" : value + "%"; }
            @Override public Integer fromString(String value) { return null; }
        });
        cmbZoom.setValue(current.zoomPercent());
        cmbZoom.setMaxWidth(Double.MAX_VALUE);

        cmbVision.getItems().setAll(VisionOption.values());
        cmbVision.setConverter(new StringConverter<>() {
            @Override public String toString(VisionOption option) { return option == null ? "" : option.toString(); }
            @Override public VisionOption fromString(String value) { return null; }
        });
        cmbVision.setValue(VisionOption.from(current.visionCapable()));
        cmbVision.setMaxWidth(Double.MAX_VALUE);

        initGrid(keyRow);
    }

    private void initGrid(HBox keyRow) {
        GridPane grid = new GridPane();
        grid.setHgap(12);
        grid.setVgap(8);
        grid.setPadding(new Insets(16, 16, 12, 16));
        grid.setPrefWidth(550);

        grid.add(new Label("模型提供商:"), 0, 1);
        grid.add(cmbProvider, 1, 1);
        grid.add(new Label("Base URL:"), 0, 2);
        grid.add(txtBaseUrl, 1, 2);
        grid.add(new Label("模型名称:"), 0, 3);
        grid.add(txtModelId, 1, 3);
        grid.add(new Label("上下文窗口:"), 0, 4);
        grid.add(txtWindow, 1, 4);
        VBox visionBox = visionRow();
        visionBox.setMaxWidth(Double.MAX_VALUE);
        grid.add(new Label("视觉识别:"), 0, 5);
        grid.add(visionBox, 1, 5);
        grid.add(new Label("API Key:"), 0, 6);
        grid.add(keyRow, 1, 6);
        grid.add(lblKeyHint, 1, 7);
        txtToolRounds.setId("txtToolRounds");
        txtToolRounds.setPromptText("留空恢复默认值（" + AppSettings.DEFAULT_MAX_TOOL_ROUNDS + " 轮）");
        grid.add(new Label("工具调用轮数上限:"), 0, 8);
        grid.add(txtToolRounds, 1, 8);
        grid.add(new Label("界面主题:"), 0, 9);
        grid.add(cmbTheme, 1, 9);
        grid.add(new Label("全局缩放:"), 0, 10);
        grid.add(cmbZoom, 1, 10);

        GridPane.setHgrow(cmbProvider, Priority.ALWAYS);
        GridPane.setHgrow(txtBaseUrl, Priority.ALWAYS);
        GridPane.setHgrow(txtModelId, Priority.ALWAYS);
        GridPane.setHgrow(keyRow, Priority.ALWAYS);
        GridPane.setHgrow(cmbTheme, Priority.ALWAYS);
        GridPane.setHgrow(visionBox, Priority.ALWAYS);

        choices.setMaxWidth(Double.MAX_VALUE);
        choices.setMinWidth(100);
        HBox.setHgrow(choices, Priority.ALWAYS);
        HBox actions = new HBox(8, choices, add, remove, makeDefault);
        actions.setPadding(new Insets(8, 16, 0, 16));
        grid.add(new Label("显示名:"), 0, 0);
        grid.add(name, 1, 0);
        getDialogPane().setContent(new VBox(actions, grid));
    }

    private VBox visionRow() {
        Label hint = new Label("仅影响按需图片识别，不会自动发送图片");
        hint.getStyleClass().add("muted-label");
        hint.setWrapText(true);
        return new VBox(4, cmbVision, hint);
    }

    private void display(int index) {
        loading = true;
        active = index;
        Profile profile = profiles.get(index);
        choices.getItems().setAll(profiles);
        choices.getSelectionModel().select(index);
        boolean isDefault = profile.id().equals(defaultId);
        remove.setDisable(isDefault);
        makeDefault.setDisable(isDefault);
        makeDefault.setText(isDefault ? "全局默认" : "设为全局默认");
        AppSettings settings = profile.settings();
        name.setText(profile.name());
        chkShowApiKey.setSelected(false);
        cmbProvider.setValue(settings.provider());
        txtBaseUrl.setText(settings.effectiveBaseUrl());
        txtModelId.setText(settings.effectiveModelId());
        txtApiKeyHidden.setText(settings.apiKey());
        txtToolRounds.setText(Integer.toString(settings.maxToolRounds()));
        txtWindow.setText(settings.contextWindowOverride() == 0 ? "" : Integer.toString(settings.contextWindowOverride()));
        cmbVision.setValue(VisionOption.from(settings.visionCapable()));
        loading = false;
    }

    private void remember() {
        profiles.set(active, new Profile(profiles.get(active).id(), name.getText().strip(), buildResult()));
    }

    private void choose(int index) {
        if (loading || index < 0 || index == active) return;
        if (saveDraft()) display(index);
    }

    private boolean saveDraft() {
        String error = validateInputs();
        if (error == null) {
            remember();
            return true;
        }
        loading = true;
        choices.getSelectionModel().select(active);
        loading = false;
        Alert alert = new Alert(Alert.AlertType.WARNING, error, ButtonType.OK);
        themeManager.styleDialog(alert);
        alert.showAndWait();
        return false;
    }

    private void addProfile() {
        if (!saveDraft()) return;
        String next = "新配置";
        List<String> names = profiles.stream().map(Profile::name).toList();
        for (int suffix = 2; names.contains(next); suffix++) next = "新配置 " + suffix;
        profiles.add(new Profile(UUID.randomUUID().toString(), next, AppSettings.defaults()));
        display(profiles.size() - 1);
        name.requestFocus();
        name.selectAll();
    }

    private void changeDefault() {
        if (!saveDraft()) return;
        defaultId = profiles.get(active).id();
        display(active);
    }

    private void deleteProfile() {
        String id = profiles.get(active).id();
        long count = original.overrides().values().stream().filter(id::equals).count();
        if (count > 0) {
            Alert alert = new Alert(Alert.AlertType.CONFIRMATION,
                    "保存后，" + count + " 个工作区将改为跟随全局默认。确认删除？", ButtonType.OK, ButtonType.CANCEL);
            themeManager.styleDialog(alert);
            if (alert.showAndWait().orElse(ButtonType.CANCEL) != ButtonType.OK) return;
        }
        profiles.remove(active);
        display(Math.min(active, profiles.size() - 1));
    }

    private ModelCatalog buildCatalog() {
        remember();
        List<Profile> updated = profiles.stream().map(profile -> {
            AppSettings settings = profile.settings();
            return new Profile(profile.id(), profile.name(), new AppSettings(settings.provider(), settings.baseUrl(),
                    settings.modelId(), settings.apiKey(), cmbTheme.getValue(), cmbZoom.getValue(),
                    settings.contextWindowOverride(), settings.visionCapable(), settings.maxToolRounds()));
        }).toList();
        return new ModelCatalog(updated, defaultId, original.overrides());
    }

    private void bindEvents() {
        choices.setOnAction(event -> choose(choices.getSelectionModel().getSelectedIndex()));
        remove.setOnAction(event -> deleteProfile());
        makeDefault.setOnAction(event -> changeDefault());
        add.setOnAction(event -> addProfile());
        cmbTheme.valueProperty().addListener((obs, previous, theme) -> {
            if (theme == null) return;
            themeManager.setTheme(theme);
            themeManager.styleDialog(this);
        });

        txtModelId.textProperty().addListener((obs, previous, value) -> txtWindow.clear());
        txtBaseUrl.textProperty().addListener((obs, previous, value) -> txtWindow.clear());
        cmbProvider.valueProperty().addListener((obs, oldPreset, newPreset) -> {
            if (newPreset == null) {
                return;
            }
            if (newPreset != ModelProviderPreset.CUSTOM) {
                txtBaseUrl.setText(newPreset.defaultBaseUrl());
                txtModelId.setText(newPreset.defaultModelId());
            } else if (oldPreset != null && oldPreset != ModelProviderPreset.CUSTOM) {
                if (txtBaseUrl.getText().trim().equals(oldPreset.defaultBaseUrl())) {
                    txtBaseUrl.clear();
                }
                if (txtModelId.getText().trim().equals(oldPreset.defaultModelId())) {
                    txtModelId.clear();
                }
            }
            updateKeyHint(newPreset, txtApiKeyHidden.getText());
        });

        txtApiKeyHidden.textProperty().addListener((obs, oldVal, newVal) ->
                updateKeyHint(cmbProvider.getValue(), newVal));

        chkShowApiKey.selectedProperty().addListener((obs, oldVal, show) -> {
            txtApiKeyVisible.setVisible(show);
            txtApiKeyVisible.setManaged(show);
            txtApiKeyHidden.setVisible(!show);
            txtApiKeyHidden.setManaged(!show);
        });
    }

    private void updateKeyHint(ModelProviderPreset preset, String currentInput) {
        if (preset == null) {
            lblKeyHint.setText("");
            return;
        }
        String envVar = preset.fallbackEnvVar();
        boolean hasSavedInput = currentInput != null && !currentInput.isBlank();
        if (!hasSavedInput && envVar != null && !envVar.isBlank()) {
            String envVal = System.getenv(envVar);
            if (envVal != null && !envVal.isBlank()) {
                lblKeyHint.setText("当前留空将使用环境变量 " + envVar + "。");
                return;
            }
            lblKeyHint.setText("密钥将保存于本地数据库；留空时尝试读取环境变量 " + envVar + "。");
            return;
        }
        lblKeyHint.setText("密钥仅保存于本地 SQLite 数据库中，仅用于直连所配置端点。");
    }

    private String validateInputs() {
        String displayName = name.getText().strip();
        if (displayName.isBlank()) return "显示名不能为空。";
        for (int index = 0; index < profiles.size(); index++) {
            if (active != index && profiles.get(index).name().equals(displayName)) return "显示名已存在。";
        }
        String url = txtBaseUrl.getText() == null ? "" : txtBaseUrl.getText().trim();
        if (url.isBlank() || (!url.startsWith("http://") && !url.startsWith("https://"))) {
            return "Base URL 必须以 http:// 或 https:// 开头。";
        }
        String model = txtModelId.getText() == null ? "" : txtModelId.getText().trim();
        if (model.isBlank()) {
            return "模型名称不能为空。";
        }
        try {
            if (toolRounds() <= 0) return "工具调用轮数上限必须为正整数。";
        } catch (NumberFormatException ex) {
            return "请输入有效的工具调用轮数，或留空恢复默认值。";
        }
        if (!txtWindow.getText().isBlank()) {
            try {
                if (windowOverride() <= 0) return "上下文窗口必须为正整数。";
            } catch (NumberFormatException ex) {
                return "请输入有效的上下文窗口 Token 数，或留空自动识别。";
            }
        }
        return null;
    }

    private int toolRounds() {
        String value = txtToolRounds.getText().strip();
        return value.isBlank() ? AppSettings.DEFAULT_MAX_TOOL_ROUNDS : Integer.parseInt(value);
    }

    private int windowOverride() {
        String value = txtWindow.getText().trim();
        return value.isBlank() ? 0 : Integer.parseInt(value);
    }

    private AppSettings buildResult() {
        return new AppSettings(
                cmbProvider.getValue(),
                txtBaseUrl.getText(),
                txtModelId.getText(),
                txtApiKeyHidden.getText(),
                cmbTheme.getValue(), cmbZoom.getValue(), windowOverride(), selectedVision(), toolRounds()
        );
    }

    private Boolean selectedVision() {
        VisionOption option = cmbVision.getValue();
        return option == null ? null : option.value();
    }
}
