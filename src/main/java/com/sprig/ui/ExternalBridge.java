package com.sprig.ui;

import com.sprig.application.ExternalOpenService;
import com.sprig.application.ExternalOpenService.OpenResult;

/** 默认应用打开的系统边界：生产委托 ExternalOpenService，界面测试可替换为确定性实现。 */
interface ExternalBridge {
    OpenResult open(String workspaceId, String relativePath);

    OpenResult openFolder(String workspaceId, String relativePath);

    String absolutePath(String workspaceId, String relativePath);

    ExternalBridge UNAVAILABLE = new ExternalBridge() {
        @Override
        public OpenResult open(String workspaceId, String relativePath) {
            return OpenResult.fail(true, "当前桌面环境不支持默认应用打开，请复制路径后手动打开", null);
        }

        @Override
        public OpenResult openFolder(String workspaceId, String relativePath) {
            return OpenResult.fail(true, "当前桌面环境不支持打开所在目录，请复制路径后手动打开", null);
        }

        @Override
        public String absolutePath(String workspaceId, String relativePath) {
            return relativePath;
        }
    };

    static ExternalBridge of(ExternalOpenService service) {
        if (service == null) {
            return UNAVAILABLE;
        }
        return new ExternalBridge() {
            @Override
            public OpenResult open(String workspaceId, String relativePath) {
                return service.openInDefaultApp(workspaceId, relativePath);
            }

            @Override
            public OpenResult openFolder(String workspaceId, String relativePath) {
                return service.openFolder(workspaceId, relativePath);
            }

            @Override
            public String absolutePath(String workspaceId, String relativePath) {
                return service.absolutePath(workspaceId, relativePath).toString();
            }
        };
    }
}
