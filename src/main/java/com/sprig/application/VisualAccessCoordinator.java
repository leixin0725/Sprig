package com.sprig.application;

import com.sprig.domain.AppSettings;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.function.BooleanSupplier;

/**
 * 将模型循环的视觉许可请求绑定到当前轮次的监听器与配置：先校验模型视觉能力，再请求用户逐次许可；
 * 取消、异常或非支持配置一律不发送图片。
 */
final class VisualAccessCoordinator {

    private static final Logger log = LoggerFactory.getLogger(VisualAccessCoordinator.class);

    private VisualAccessCoordinator() {
    }

    static VisualAccessBroker bind(ChatStreamListener listener, AppSettings settings,
                                   BooleanSupplier stopped, String requestId) {
        return request -> {
            if (stopped.getAsBoolean()) {
                return VisualAccessBroker.Outcome.CANCELLED;
            }
            AppSettings effective = settings == null ? AppSettings.defaults() : settings;
            if (!effective.supportsVision()) {
                return VisualAccessBroker.Outcome.UNSUPPORTED;
            }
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
            return approved ? VisualAccessBroker.Outcome.APPROVED : VisualAccessBroker.Outcome.DENIED;
        };
    }
}
