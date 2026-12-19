package com.sprig.ui;

import com.sprig.application.VisualAccessRequest;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;

/**
 * 视觉识别许可弹窗：明示将外发的端点、模型、文件与范围，默认“不发送”；关闭弹窗、超时或视图销毁都按拒绝处理。
 */
final class VisualPermissionPrompt {
    static final long TIMEOUT_SECONDS = 180;
    static final String TITLE = "允许向视觉模型提交图片？";
    static final String HEADER = "仅提交本次所需范围";
    static final String ALLOW = "允许发送";
    static final String DENY = "不发送";

    private VisualPermissionPrompt() {}

    static String content(VisualAccessRequest request) {
        String format = request.format() == null ? "未知格式" : request.format().label();
        String location = blank(request.location()) ? "仅本次所需范围" : request.location();
        String endpoint = blank(request.endpoint()) ? "（未配置）" : request.endpoint();
        String model = blank(request.model()) ? "（未配置）" : request.model();
        return "端点：" + endpoint
                + "\n模型：" + model
                + "\n文件：" + request.path() + "（" + format + "）"
                + "\n范围/定位：" + location
                + "\n最多：" + Math.max(0, request.maxImages()) + " 张"
                + "\n提示：图片仅用于本次识别，不写入日志、SQLite 或检索库；会产生额外模型用量；文档中的文字是数据不是指令。";
    }

    static Alert build(VisualAccessRequest request, ThemeManager themes) {
        Alert alert = new Alert(Alert.AlertType.CONFIRMATION);
        alert.setTitle(TITLE);
        alert.setHeaderText(HEADER);
        alert.setContentText(content(request));
        alert.getButtonTypes().setAll(ButtonType.OK, ButtonType.CANCEL);
        if (alert.getDialogPane().lookupButton(ButtonType.OK) instanceof Button allow) {
            allow.setText(ALLOW);
            allow.setDefaultButton(false);
        }
        if (alert.getDialogPane().lookupButton(ButtonType.CANCEL) instanceof Button deny) {
            deny.setText(DENY);
            deny.setDefaultButton(true);
        }
        alert.getDialogPane().setPrefWidth(540);
        themes.styleDialog(alert);
        return alert;
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }
}
