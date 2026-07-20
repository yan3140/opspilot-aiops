package com.opspilot.knowledge.support;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.ai.document.Document;
import org.springframework.stereotype.Component;

/**
 * 按 Markdown 标题保存语义边界，再在章节内部做定长重叠切块。
 * 重叠区保留上下文，标题前缀则让只嵌入正文的模型也能感知章节语义。
 */
@Component
public class KnowledgeChunker {

    private static final Pattern HEADING = Pattern.compile("^#{1,6}\\s+(.+?)\\s*$");
    private static final int MAX_SECTION_PREFIX = 200;

    private final int targetSize;
    private final int overlapSize;

    public KnowledgeChunker() {
        this(700, 100);
    }

    public KnowledgeChunker(int targetSize, int overlapSize) {
        if (targetSize <= 0 || overlapSize < 0 || overlapSize >= targetSize) {
            throw new IllegalArgumentException("切块大小必须为正数，且重叠长度必须小于切块大小");
        }
        this.targetSize = targetSize;
        this.overlapSize = overlapSize;
    }

    public List<Document> chunk(long documentId, String title, String source, String content) {
        List<Section> sections = splitSections(title, content);
        List<Document> result = new ArrayList<>();
        int chunkIndex = 0;
        for (Section section : sections) {
            for (String text : splitSection(section)) {
                Map<String, Object> metadata = Map.of(
                    "documentId", documentId,
                    "title", title,
                    "source", source,
                    "section", section.title(),
                    "chunkIndex", chunkIndex
                );
                result.add(Document.builder()
                    .id(stableChunkId(documentId, chunkIndex))
                    .text(text)
                    .metadata(metadata)
                    .build());
                chunkIndex++;
            }
        }
        return List.copyOf(result);
    }

    private List<Section> splitSections(String title, String content) {
        String normalized = content == null ? "" : content.replace("\r\n", "\n").replace('\r', '\n');
        List<Section> sections = new ArrayList<>();
        String currentTitle = normalizedTitle(title);
        StringBuilder body = new StringBuilder();
        for (String line : normalized.split("\n", -1)) {
            Matcher matcher = HEADING.matcher(line);
            if (matcher.matches()) {
                addSectionIfPresent(sections, currentTitle, body);
                currentTitle = normalizedTitle(matcher.group(1));
                body = new StringBuilder();
            } else {
                if (!body.isEmpty()) {
                    body.append('\n');
                }
                body.append(line);
            }
        }
        addSectionIfPresent(sections, currentTitle, body);
        if (sections.isEmpty()) {
            sections.add(new Section(currentTitle, ""));
        }
        return sections;
    }

    private void addSectionIfPresent(List<Section> sections, String title, StringBuilder body) {
        String text = body.toString().strip();
        if (!text.isEmpty()) {
            sections.add(new Section(title, text));
        }
    }

    private List<String> splitSection(Section section) {
        String prefix = sectionPrefix(section.title());
        int bodyCapacity = targetSize - prefix.length();
        String body = section.body();
        if (body.isEmpty()) {
            return List.of(prefix.stripTrailing());
        }
        List<String> chunks = new ArrayList<>();
        int start = 0;
        while (start < body.length()) {
            int end = chooseBoundary(body, start, bodyCapacity);
            chunks.add(prefix + body.substring(start, end));
            if (end == body.length()) {
                break;
            }
            start = Math.max(start + 1, end - Math.min(overlapSize, end - start));
        }
        return chunks;
    }

    private int chooseBoundary(String body, int start, int capacity) {
        int hardEnd = Math.min(body.length(), start + capacity);
        if (hardEnd == body.length()) {
            return hardEnd;
        }
        int minimumUsefulBoundary = start + capacity / 2;
        for (int index = hardEnd; index > minimumUsefulBoundary; index--) {
            char previous = body.charAt(index - 1);
            if (previous == '\n' || Character.isWhitespace(previous)) {
                return index;
            }
        }
        return hardEnd;
    }

    private String sectionPrefix(String section) {
        String safe = section.length() <= MAX_SECTION_PREFIX
            ? section
            : section.substring(0, MAX_SECTION_PREFIX);
        return safe + "\n";
    }

    private String normalizedTitle(String title) {
        return title == null || title.isBlank() ? "正文" : title.strip();
    }

    private String stableChunkId(long documentId, int chunkIndex) {
        String source = documentId + ":" + chunkIndex;
        return UUID.nameUUIDFromBytes(source.getBytes(StandardCharsets.UTF_8)).toString();
    }

    private record Section(String title, String body) {
    }
}
