package com.opspilot.knowledge.core.port;

import com.opspilot.knowledge.core.domain.IndexTask;

public interface TaskGateway {

    void enqueue(IndexTask task);
}
