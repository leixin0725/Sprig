package com.sprig.domain;

/** 来源引用与当前工作区文件的关系。 */
public enum SourceStatus {
    FRESH,
    STALE,
    MISSING,
    UNKNOWN
}
