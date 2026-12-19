package com.sprig.domain.document;

import java.util.Locale;

/** 备份策略：用户明确要求备份时 required 失败即中止；明确不要备份时 none；否则由服务按操作风险决定。 */
public enum BackupMode {
    AUTO, REQUIRED, NONE;

    public static BackupMode parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return AUTO;
        }
        try {
            return valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("不支持的备份策略: " + raw + "（可选 auto/required/none）");
        }
    }
}
