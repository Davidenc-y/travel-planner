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
