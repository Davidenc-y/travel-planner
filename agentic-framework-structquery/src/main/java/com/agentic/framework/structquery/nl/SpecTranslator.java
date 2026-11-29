package com.agentic.framework.structquery.nl;

import java.util.Map;

/** NL→Spec 翻译 SPI（CV-C6a op1；宿主消费面=C8 Facade/C9 IntentService）。 */
public interface SpecTranslator {

    /** @param hints 调用方提示（entity=指定候选实体；其余键透传提示词 {{hints}} 面）。 */
    TranslationResult translate(String question, Map<String, Object> hints);
}
