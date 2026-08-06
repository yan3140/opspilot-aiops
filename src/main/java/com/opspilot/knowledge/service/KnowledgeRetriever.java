package com.opspilot.knowledge.service;

import com.opspilot.knowledge.dto.KnowledgeCitation;
import com.opspilot.knowledge.core.retrieval.RetrievalQuery;
import com.opspilot.knowledge.core.retrieval.RetrievalResult;
import java.util.List;

public interface KnowledgeRetriever {

    /**
     * 富检索结果供新调用方读取模式与降级原因；保留默认实现使旧的单方法 Lambda Adapter 继续可用。
     */
    default RetrievalResult retrieve(RetrievalQuery query) {
        throw new UnsupportedOperationException("当前 KnowledgeRetriever 未实现结构化检索");
    }

    List<KnowledgeCitation> search(String query);
}
