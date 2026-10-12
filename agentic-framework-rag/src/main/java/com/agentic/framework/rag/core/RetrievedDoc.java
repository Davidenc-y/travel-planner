package com.agentic.framework.rag.core;

import java.util.Objects;

/**
 * BE-7：检索单元载体（BL-5a 由 record 升格顶层抽象基类，E-98 泛型定界方向固定+实现自由）。
 *
 * <p>R2 兼容面：组件式 accessor {@code id()}/{@code content()}/{@code score()} 与 record
 * 形态同名同义；equals/hashCode 按字段重写（getClass 严格同类语义=record 等价）——
 * 策略排序/去重语义零漂移。业务子类经 protected 构造扩展（框架禁无界泛型与裸类型注入）。</p>
 */
public abstract class RetrievedDoc {

    private final String id;
    private final String content;
    private final float score;

    protected RetrievedDoc(String id, String content, float score) {
        this.id = id;
        this.content = content;
        this.score = score;
    }

    public String id() {
        return id;
    }

    public String content() {
        return content;
    }

    public float score() {
        return score;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (o == null || getClass() != o.getClass()) {
            return false;
        }
        RetrievedDoc other = (RetrievedDoc) o;
        return Float.compare(other.score, score) == 0
                && Objects.equals(id, other.id)
                && Objects.equals(content, other.content);
    }

    @Override
    public int hashCode() {
        return Objects.hash(id, content, score);
    }

    @Override
    public String toString() {
        return "RetrievedDoc[id=" + id + ", content=" + content + ", score=" + score + "]";
    }
}
