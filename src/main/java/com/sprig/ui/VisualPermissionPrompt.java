package com.sprig.ui;

import com.sprig.application.VisualAccessRequest;
import com.sprig.domain.document.DocumentFormat;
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
        if (request.format() == DocumentFormat.PDF && !request.version().isBlank()) {
            return "文件：" + request.path() + "\n模型：" + model + "\n端点：" + endpoint
                    + "\n允许本轮按需分批发送这份 PDF 的页面图片吗？完整阅读可能涉及全部页面。"
                    + "\n仅限当前文件版本，每批最多 " + request.maxImages() + " 张，可能增加模型用量。"
                    + "\n不发送时仍可使用文字。图片不写入日志、SQLite 或检索库。";
        }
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
