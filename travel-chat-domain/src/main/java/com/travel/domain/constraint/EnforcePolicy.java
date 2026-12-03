package com.travel.domain.constraint;

/** CW-C5a：enforce 策略三键载体（默认全关=旧行为）。 */
public record EnforcePolicy(boolean aggregate, boolean listOrdered, boolean listCompleteFilter) {

    public static EnforcePolicy allOff() {
        return new EnforcePolicy(false, false, false);
    }
}
