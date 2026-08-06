package com.opspilot.knowledge.support;

import com.opspilot.knowledge.core.port.TokenCounter;
import org.springframework.stereotype.Component;

/**
 * 无模型依赖的保守 Token 估算器：CJK 字符按一个 Token，其他连续字符每四个约一个 Token。
 * 它只用于“全文能否安全放进上下文”的路由；实际模型计费仍以供应商 tokenizer 为准。
 */
@Component
public class OpsPilotTokenCounter implements TokenCounter {

    @Override
    public long countTokens(String text) {
        if (text == null || text.isBlank()) {
            return 0;
        }
        long cjkTokens = 0;
        long otherCharacters = 0;
        for (int offset = 0; offset < text.length();) {
            int codePoint = text.codePointAt(offset);
            if (isCjk(codePoint)) {
                cjkTokens++;
            } else if (!Character.isWhitespace(codePoint)) {
                otherCharacters++;
            }
            offset += Character.charCount(codePoint);
        }
        return cjkTokens + (otherCharacters + 3) / 4;
    }

    private boolean isCjk(int codePoint) {
        Character.UnicodeBlock block = Character.UnicodeBlock.of(codePoint);
        return block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS
            || block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_A
            || block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_B
            || block == Character.UnicodeBlock.CJK_COMPATIBILITY_IDEOGRAPHS;
    }
}
