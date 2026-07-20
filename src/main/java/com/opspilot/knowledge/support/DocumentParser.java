package com.opspilot.knowledge.support;

import com.opspilot.knowledge.exception.InvalidKnowledgeDocumentException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.ai.reader.tika.TikaDocumentReader;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.stereotype.Component;

/** 只负责把受支持文件变成规范文本，不承担大小、去重和持久化职责。 */
@Component
public class DocumentParser {

    private static final Pattern FIRST_MARKDOWN_TITLE = Pattern.compile("(?m)^#\\s+(.+?)\\s*$");

    public ParsedKnowledgeDocument parse(String filename, byte[] bytes) {
        String extension = extension(filename);
        return switch (extension) {
            case "md", "markdown" -> parseMarkdown(filename, bytes);
            case "pdf" -> parsePdf(filename, bytes);
            default -> throw new InvalidKnowledgeDocumentException("只支持 Markdown 或 PDF 文档");
        };
    }

    private ParsedKnowledgeDocument parseMarkdown(String filename, byte[] bytes) {
        String content = decodeUtf8(bytes).strip();
        ensureNotEmpty(content);
        Matcher titleMatcher = FIRST_MARKDOWN_TITLE.matcher(content);
        String title = titleMatcher.find() ? titleMatcher.group(1).strip() : baseName(filename);
        return new ParsedKnowledgeDocument(title, filename, content);
    }

    private ParsedKnowledgeDocument parsePdf(String filename, byte[] bytes) {
        if (!hasPdfSignature(bytes)) {
            throw new InvalidKnowledgeDocumentException("PDF 文件头不合法");
        }
        try {
            ByteArrayResource resource = new ByteArrayResource(bytes) {
                @Override
                public String getFilename() {
                    return filename;
                }
            };
            String content = new TikaDocumentReader(resource).get().stream()
                .map(document -> document.getText() == null ? "" : document.getText())
                .filter(text -> !text.isBlank())
                .reduce((left, right) -> left + "\n" + right)
                .orElse("")
                .strip();
            ensureNotEmpty(content);
            return new ParsedKnowledgeDocument(baseName(filename), filename, content);
        } catch (InvalidKnowledgeDocumentException exception) {
            throw exception;
        } catch (RuntimeException exception) {
            throw new InvalidKnowledgeDocumentException("PDF 文档解析失败", exception);
        }
    }

    private boolean hasPdfSignature(byte[] bytes) {
        byte[] signature = "%PDF-".getBytes(StandardCharsets.US_ASCII);
        if (bytes.length < signature.length) {
            return false;
        }
        for (int index = 0; index < signature.length; index++) {
            if (bytes[index] != signature[index]) {
                return false;
            }
        }
        return true;
    }

    private String decodeUtf8(byte[] bytes) {
        try {
            return StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString();
        } catch (CharacterCodingException exception) {
            throw new InvalidKnowledgeDocumentException("Markdown 文档必须使用 UTF-8 编码", exception);
        }
    }

    private void ensureNotEmpty(String content) {
        if (content.isBlank()) {
            throw new InvalidKnowledgeDocumentException("文档解析后没有可导入的正文");
        }
    }

    private String extension(String filename) {
        int dot = filename.lastIndexOf('.');
        return dot < 0 ? "" : filename.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    private String baseName(String filename) {
        int dot = filename.lastIndexOf('.');
        String base = dot > 0 ? filename.substring(0, dot) : filename;
        return base.isBlank() ? "未命名文档" : base;
    }
}
