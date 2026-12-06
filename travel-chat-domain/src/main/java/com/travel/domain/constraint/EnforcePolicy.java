package com.travel.domain.constraint;

/** CW-C5a → CX-C7：enforce 策略四键载体（默认全关=旧行为）。 */
public record EnforcePolicy(boolean aggregate, boolean listOrdered, boolean listCompleteFilter,
                            boolean verifyOnTruncated) {

    /** CX-C7：三参兼容构造（verifyOnTruncated 缺省 false=旧行为）。 */
    public EnforcePolicy(boolean aggregate, boolean listOrdered, boolean listCompleteFilter) {
        this(aggregate, listOrdered, listCompleteFilter, false);
    }
}
