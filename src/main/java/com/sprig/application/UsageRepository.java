package com.sprig.application;

import com.sprig.domain.CallUsage;
import com.sprig.domain.UsageSnapshot;

/** 每轮调用可在工具执行后补记，重复写入不增加调用次数。 */
public interface UsageRepository {
    void save(String workspace, String node, String request, CallUsage call);

    UsageSnapshot load(String workspace, String node);
}
