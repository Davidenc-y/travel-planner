package com.travel.common.dto;

/**
 * 偏好词表（重构 R1.2；CH-A3 收敛后仅存兴趣词表）。
 *
 * <p>历史：party 规范词表自 SessionFactConsolidator.PARTY_CANONICAL 与
 * ExplicitInputParser.PARTY_CANONICAL_WORDS 剪切合并而来（13 键值对）；
 * CH-A3/v2.0.9.30 按 E-148 配置单源纪律将 PARTY_CANONICAL 迁 application-chat.yml
 * {@code travel.chat.word-lists.fact.party-canonical}（经 ChatWordLists 注入读取），
 * 本类常量已删除。INTEREST_WORDS 为已登记的安全有意固化面（与前端 INTEREST_OPTIONS
 * 同款契约词表），留守代码侧。</p>
 */
public final class PreferenceVocabulary {

    private PreferenceVocabulary() {
    }

    /** M28-12：兴趣词（与前端 INTEREST_OPTIONS 同款），消费方逐词 contains 命中。 */
    public static final String[] INTEREST_WORDS = {"文化", "自然", "美食", "购物", "亲子", "休闲"};
}
