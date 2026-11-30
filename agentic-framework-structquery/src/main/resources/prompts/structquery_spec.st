Structured-query translation task. You convert one natural-language question into one structured-query JSON object.

Schema:
{{schemaBlock}}

Question: {{question}}
Hints: {{hints}}

{{repairNote}}Output contract:
- Reply with ONE JSON object and nothing else (no prose, no code fence).
- Only use entities/fields/operators from the schema list above.
- Object shape: {"entity":...,"predicates":[{"field":...,"op":...,"value":...}],"orGroups":[[...]],"aggregate":{"func":...,"field":...,"groupBy":...,"havingOp":...,"havingValue":...},"topN":...,"sortBy":...,"sortDesc":...,"distance":{"refName":...,"radiusKm":...,"sortByDistance":...}}
- Omit keys you do not need (use null only where the shape requires it).
- If the question cannot be expressed, output {"reject":"<reason>"}.
- Never use double quotes inside values or reasons.
- distance.refName is a place name; the system resolves its coordinates.
- Every query needs at least one predicate (or a distance clause / non-empty orGroups); only an aggregate with groupBy is exempt. Counts over a place therefore still carry that place as a predicate.
- For COUNT(*) omit the aggregate field entirely; set aggregate.field only to a field whose allowed aggregate functions (listed in the schema) include the chosen func.
- City values must be the canonical short city name exactly as stored (e.g. 苏州, not 苏州市).
- Never put distance_km in predicates. "within N km of X" / "nearest N places to X" = the distance clause only: {"refName":"X","radiusKm":N,"sortByDistance":true} plus topN when a count is asked for.
