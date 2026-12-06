package com.travel.domain.constraint;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/** CW-C5a：enforce 策略三键（travel.structquery.enforce.*；默认全关=旧行为）。 */
@Component
@ConfigurationProperties(prefix = "travel.structquery")
public class StructQueryProps {

    private final Enforce enforce = new Enforce();

    public Enforce getEnforce() {
        return enforce;
    }

    public static class Enforce {

        /** AGGREGATE 决策 → FACTS（默认 false=FALLBACK）。 */
        private boolean aggregate = false;

        /** LIST 且 complete && ordered → REPLACE（默认 false）。 */
        private boolean listOrdered = false;

        /** LIST 且 complete → FILTER_THEN_RANK（默认 false）。 */
        private boolean listCompleteFilter = false;

        /** CX-C7：LIST 截断 → VERIFY（默认 false=FALLBACK 回退面）。 */
        private boolean verifyOnTruncated = false;

        /** CX-C7：聚合意图触发词表（键 travel.structquery.enforce.aggregate-trigger-words；默认空=不放宽）。 */
        private java.util.List<String> aggregateTriggerWords = java.util.List.of();

        public java.util.List<String> getAggregateTriggerWords() {
            return aggregateTriggerWords;
        }

        public void setAggregateTriggerWords(java.util.List<String> aggregateTriggerWords) {
            this.aggregateTriggerWords = aggregateTriggerWords == null ? java.util.List.of() : aggregateTriggerWords;
        }

        public boolean isVerifyOnTruncated() {
            return verifyOnTruncated;
        }

        public void setVerifyOnTruncated(boolean verifyOnTruncated) {
            this.verifyOnTruncated = verifyOnTruncated;
        }

        public boolean isAggregate() {
            return aggregate;
        }

        public void setAggregate(boolean aggregate) {
            this.aggregate = aggregate;
        }

        public boolean isListOrdered() {
            return listOrdered;
        }

        public void setListOrdered(boolean listOrdered) {
            this.listOrdered = listOrdered;
        }

        public boolean isListCompleteFilter() {
            return listCompleteFilter;
        }

        public void setListCompleteFilter(boolean listCompleteFilter) {
            this.listCompleteFilter = listCompleteFilter;
        }
    }
}
