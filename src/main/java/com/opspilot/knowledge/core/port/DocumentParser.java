package com.opspilot.knowledge.core.port;

import com.opspilot.knowledge.core.ingest.ParsedDocument;

public interface DocumentParser {

    ParsedDocument parse(String fileName, byte[] content);
}
