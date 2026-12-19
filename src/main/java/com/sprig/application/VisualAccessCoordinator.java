package com.sprig.application;

import com.sprig.domain.AppSettings;
import com.sprig.domain.ContextReference;
import com.sprig.domain.document.DocumentFormat;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;

/**
 * 将模型循环的视觉许可请求绑定到当前轮次的监听器与配置：先校验模型视觉能力，用户随消息上传的 PDF 仅授权该版本，其他文件由界面确认；
 * 取消、异常或非支持配置一律不发送图片。
 */
final class VisualAccessCoordinator {

    private static final Logger log = LoggerFactory.getLogger(VisualAccessCoordinator.class);

    private VisualAccessCoordinator() {
    }

    static VisualAccessBroker bind(ChatStreamListener listener, AppSettings settings,
                                   BooleanSupplier stopped, String requestId, List<ContextReference> uploads) {
        record FileVersion(String workspace, String node, String path, String version) {}
        Map<FileVersion, VisualAccessBroker.Outcome> decisions = new HashMap<>();
        // 附件来源由上传入口记录。固定引用、检索结果和历史消息不能据此获得许可。
        for (ContextReference ref : uploads) {
            if (ref.uploadedPdf()) {
                decisions.put(new FileVersion(ref.uploadWorkspaceId(), ref.nodeId(), ref.targetRef(), ref.versionSha256()),
                        VisualAccessBroker.Outcome.APPROVED);
            }
        }
        return request -> {
            if (stopped.getAsBoolean()) {
                return VisualAccessBroker.Outcome.CANCELLED;
            }
            AppSettings effective = settings == null ? AppSettings.defaults() : settings;
            if (!effective.supportsVision()) {
                return VisualAccessBroker.Outcome.UNSUPPORTED;
            }
            boolean reusable = request.format() == DocumentFormat.PDF && !request.version().isBlank();
            FileVersion key = new FileVersion(request.workspaceId(), request.nodeId(), request.path(), request.version());
            if (reusable && decisions.containsKey(key)) return decisions.get(key);
            VisualAccessRequest enriched = request.withRequestId(requestId)
                    .withEndpoint(effective.effectiveBaseUrl(), effective.effectiveModelId());
            boolean approved;
            try {
                approved = listener.onVisualPermission(enriched);
            } catch (RuntimeException ex) {
                log.warn("视觉识别许可回调失败 requestId={}", requestId, ex);
                approved = false;
            }
            if (stopped.getAsBoolean()) {
                return VisualAccessBroker.Outcome.CANCELLED;
            }
            var outcome = approved ? VisualAccessBroker.Outcome.APPROVED : VisualAccessBroker.Outcome.DENIED;
            if (reusable) decisions.put(key, outcome);
            return outcome;
        };
    }
}
