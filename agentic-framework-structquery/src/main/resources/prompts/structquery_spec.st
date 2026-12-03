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
{{promptNotes}}
