package com.sprig.ui;

import com.sprig.domain.AppSettings;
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
public final class SettingsDialog extends Dialog<AppSettings> {

    private final ComboBox<ModelProviderPreset> cmbProvider = new ComboBox<>();
    private final TextField txtBaseUrl = new TextField();
    private final TextField txtModelId = new TextField();
    private final TextField txtWindow = new TextField();
    private final PasswordField txtApiKeyHidden = new PasswordField();
    private final TextField txtApiKeyVisible = new TextField();
    private final CheckBox chkShowApiKey = new CheckBox("显示");
    private final Label lblKeyHint = new Label();
    private final ComboBox<AppTheme> cmbTheme = new ComboBox<>();
    private final ComboBox<Integer> cmbZoom = new ComboBox<>();
    private final ThemeManager themeManager;

    public SettingsDialog(AppSettings current, ThemeManager themeManager, IntConsumer previewZoom) {
        Objects.requireNonNull(current, "current settings must not be null");
        this.themeManager = Objects.requireNonNull(themeManager, "themeManager must not be null");

        setTitle("Sprig 设置");
        setHeaderText("模型提供商与界面外观设置");
        getDialogPane().getButtonTypes().addAll(ButtonType.OK, ButtonType.CANCEL);
        this.themeManager.styleDialog(this);

        initControls(current);
        bindEvents();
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

        setResultConverter(buttonType -> buttonType == ButtonType.OK ? buildResult() : null);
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

        GridPane grid = new GridPane();
        grid.setHgap(12);
        grid.setVgap(10);
        grid.setPadding(new Insets(14, 16, 10, 16));
        grid.setPrefWidth(500);

        grid.add(new Label("模型提供商:"), 0, 0);
        grid.add(cmbProvider, 1, 0);
        grid.add(new Label("Base URL:"), 0, 1);
        grid.add(txtBaseUrl, 1, 1);
        grid.add(new Label("模型名称:"), 0, 2);
        grid.add(txtModelId, 1, 2);
        grid.add(new Label("上下文窗口:"), 0, 3);
        grid.add(txtWindow, 1, 3);
        grid.add(new Label("API Key:"), 0, 4);
        grid.add(keyRow, 1, 4);
        grid.add(lblKeyHint, 1, 5);
        grid.add(new Label("界面主题:"), 0, 6);
        grid.add(cmbTheme, 1, 6);
        grid.add(new Label("全局缩放"), 0, 7);
        grid.add(cmbZoom, 1, 7);

        GridPane.setHgrow(cmbProvider, Priority.ALWAYS);
        GridPane.setHgrow(txtBaseUrl, Priority.ALWAYS);
        GridPane.setHgrow(txtModelId, Priority.ALWAYS);
        GridPane.setHgrow(keyRow, Priority.ALWAYS);
        GridPane.setHgrow(cmbTheme, Priority.ALWAYS);

        getDialogPane().setContent(grid);
    }

    private void bindEvents() {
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
        String url = txtBaseUrl.getText() == null ? "" : txtBaseUrl.getText().trim();
        if (url.isBlank() || (!url.startsWith("http://") && !url.startsWith("https://"))) {
            return "Base URL 必须以 http:// 或 https:// 开头。";
        }
        String model = txtModelId.getText() == null ? "" : txtModelId.getText().trim();
        if (model.isBlank()) {
            return "模型名称不能为空。";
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
                cmbTheme.getValue(), cmbZoom.getValue(), windowOverride()
        );
    }
}
