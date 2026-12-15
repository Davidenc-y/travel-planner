package com.agentic.framework.structquery.nl;

import com.agentic.framework.structquery.model.StructQuerySpec;
import com.agentic.framework.structquery.schema.SchemaCatalog;
import com.agentic.framework.structquery.schema.SchemaRegistry;
import com.agentic.framework.structquery.validate.DefaultSpecValidator;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * CV-C6a：LLM→Spec 翻译器（框架纯 JDK 核心+jackson；零 Spring/travel 依赖）。
 *
 * <p>流程（方案 C6 op1-3）：①候选实体=hints.entity 指定否则 registry 全部，schema 清单
 * 渲染进提示词（模板由构造注入 promptLoader 加载，缺省=内联契约面；C6b 落
 * resources/prompts/structquery_spec.st 外置面）；输出契约=只输出一个 JSON 对象、字段/
 * 算子/实体只能取自给定清单、无法表达时 {@code {"reject":"<原因>"}}、判词与值内禁英文
 * 双引号、distance.refName=地点名由系统解析坐标。②解析=截取首个平衡 {@code {…}}→
 * Jackson 读树→构造 {@link StructQuerySpec}（未知字段/算子/实体→UNPARSEABLE；值经
 * ValueNormalizer；refName 经 RefPointResolver，解析失败→REJECTED(ref_point_unresolved)）。
 * ③校验=validators.forEntity(entity).validate；CV-C6b：SpecRejectException→修复环
 * （拒绝原因追加提示词 {{repairNote}} 重来一轮，maxRepairRounds 默认 1）→ 仍拒 →
 * REJECTED(reason)。模板外置载体=resources/prompts/structquery_spec.st（promptLoader
 * 缺位/模板缺空=内联 DEFAULT_TEMPLATE 兜底）。</p>
 */
public class LlmSpecTranslator implements SpecTranslator {

    /** 提示词模板资源名（promptLoader 的入参键；C6b 外置 .st 载体）。 */
    public static final String TEMPLATE_NAME = "prompts/structquery_spec.st";

    /** 缺省内联契约面（promptLoader 缺位/模板缺空时兜底；C6b 外置后保持=纯新增面）。 */
    static final String DEFAULT_TEMPLATE = "You translate a natural-language question into a"
            + " structured query JSON.\n"
            + "{{schemaBlock}}\n"
            + "Question: {{question}}\n"
            + "Hints: {{hints}}\n"
            + "{{repairNote}}"
            + "Output contract: reply with ONE JSON object and nothing else.\n"
            + "Only use entities/fields/operators from the schema list above.\n"
            + "If the question cannot be expressed, output {\"reject\":\"<reason>\"}.\n"
            + "Never use double quotes inside values or reasons.\n"
            + "distance.refName is a place name; the system resolves its coordinates.\n";

    private final SchemaRegistry registry;

    private final TextGenerator generator;

    private final SpecValidatorFactory validators;

    private final ValueNormalizer normalizer;

    private final RefPointResolver refPoints;

    private final ObjectMapper mapper;

    private final int maxRepairRounds;

    private final java.util.function.Function<String, String> promptLoader;

    public LlmSpecTranslator(SchemaRegistry registry, TextGenerator generator,
                             SpecValidatorFactory validators, ValueNormalizer normalizer,
                             RefPointResolver refPoints, ObjectMapper mapper,
                             int maxRepairRounds, java.util.function.Function<String, String> promptLoader) {
        this.registry = registry;
        this.generator = generator;
        this.validators = validators;
        this.normalizer = normalizer;
        this.refPoints = refPoints;
        this.mapper = mapper;
        this.maxRepairRounds = maxRepairRounds;
        this.promptLoader = promptLoader;
    }

    @Override
    public TranslationResult translate(String question, Map<String, Object> hints) {
        if (question == null || question.isBlank()) {
            return TranslationResult.of(TranslationResult.Status.EMPTY, null, null, "empty_question");
        }
        String hinted = hints == null ? null : textOrNull(hints.get("entity"));
        // ①候选实体=hints.entity 指定，否则 registry 全部
        boolean hintedFace = hinted != null && !hinted.isBlank();
        List<String> candidates = hintedFace ? List.of(hinted) : List.copyOf(registry.names());
        if (candidates.isEmpty()) {
            return TranslationResult.of(TranslationResult.Status.REJECTED, null, null,
                    "schema_not_registered:none");
        }
        if (hintedFace && !registry.names().contains(hinted)) {
            return TranslationResult.of(TranslationResult.Status.REJECTED, hinted, null,
                    "schema_not_registered:" + hinted);
        }
        String entityFace = hintedFace ? hinted : null;
        Map<String, Object> hintMap = hints == null ? Map.of() : hints;
        String schemaBlock = renderSchema(candidates);
        // CV-C6b：修复环——校验拒绝（SpecRejectException）→ 拒绝原因追加提示词重试
        // maxRepairRounds 轮（默认 1）→ 仍拒 → REJECTED(reason)。reject 面/UNPARSEABLE/
        // EMPTY=非修复环面直返（方案字面：环仅由 SpecRejectException 触发）。
        int maxRounds = 1 + Math.max(0, maxRepairRounds);
        String[] rejectHolder = new String[1];
        for (int round = 0; round < maxRounds; round++) {
            String prompt = renderPrompt(schemaBlock, question, hintMap, rejectHolder[0]);
            String out;
            try {
                out = generator.generate(prompt);
            } catch (Exception e) {
                return TranslationResult.of(TranslationResult.Status.REJECTED, entityFace, null,
                        "nl_error:" + e.getClass().getSimpleName() + ":" + String.valueOf(e.getMessage()));
            }
            TranslationResult r = parseAndValidate(out, entityFace, candidates,
                    round < maxRounds - 1, rejectHolder);
            if (r != null) {
                return r;
            }
        }
        return TranslationResult.of(TranslationResult.Status.REJECTED, entityFace, null,
                rejectHolder[0]);
    }

    /**
     * 单轮解析+校验（CV-C6b：allowRepair=true 且校验拒绝 → 返回 null=修复环信号，
     * rejectHolder 载入拒绝原因；其余终态直接返回结果）。
     */
    private TranslationResult parseAndValidate(String out, String entityFace,
                                               List<String> candidates, boolean allowRepair,
                                               String[] rejectHolder) {
        String json = extractFirstJsonObject(out);
        if (json == null) {
            // CY-C2b：allowRepair=修复环信号（UNPARSEABLE 亦可修复重试）
            if (allowRepair) {
                rejectHolder[0] = "no_json_object";
                return null;
            }
            return TranslationResult.of(TranslationResult.Status.UNPARSEABLE, entityFace, null,
                    "no_json_object");
        }
        JsonNode root;
        try {
            root = mapper.readTree(json);
        } catch (Exception e) {
            if (allowRepair) {
                rejectHolder[0] = "bad_json";
                return null;
            }
            return TranslationResult.of(TranslationResult.Status.UNPARSEABLE, entityFace, null,
                    "bad_json");
        }
        if (root.hasNonNull("reject")) {
            return TranslationResult.of(TranslationResult.Status.REJECTED, entityFace, null,
                    root.path("reject").asText());
        }
        String entity = root.hasNonNull("entity") ? root.path("entity").asText()
                : (entityFace != null ? entityFace
                        : (candidates.isEmpty() ? null : candidates.get(0)));
        if (entity == null || !registry.names().contains(entity)) {
            return TranslationResult.of(TranslationResult.Status.UNPARSEABLE, entity, null,
                    "unknown_entity:" + entity);
        }
        // ②解析（未知字段/算子→UNPARSEABLE；值归一/refName 解析面）
        Parsed parsed = parseSpec(entity, root);
        if (parsed.unparseable != null) {
            if (allowRepair) {
                rejectHolder[0] = parsed.unparseable;
                return null;
            }
            return TranslationResult.of(TranslationResult.Status.UNPARSEABLE, entity, null,
                    parsed.unparseable);
        }
        if (parsed.rejected != null) {
            return TranslationResult.of(TranslationResult.Status.REJECTED, entity, parsed.spec,
                    parsed.rejected);
        }
        // ③校验（CV-C6b：拒绝→修复环信号/终态 REJECTED(reason)）
        try {
            validators.forEntity(entity).validate(parsed.spec);
        } catch (DefaultSpecValidator.SpecRejectException e) {
            if (allowRepair) {
                rejectHolder[0] = e.reason;
                return null;
            }
            return TranslationResult.of(TranslationResult.Status.REJECTED, entity, parsed.spec,
                    e.reason);
        }
        return TranslationResult.of(TranslationResult.Status.OK, entity, parsed.spec, null);
    }

    // ===== 解析面 =====

    private static final class Parsed {
        StructQuerySpec spec;
        String unparseable;
        String rejected;
    }

    private Parsed parseSpec(String entity, JsonNode root) {
        Parsed p = new Parsed();
        SchemaCatalog catalog = registry.require(entity);
        List<StructQuerySpec.Predicate> predicates = new ArrayList<>();
        JsonNode preds = root.path("predicates");
        if (preds.isArray()) {
            for (JsonNode n : preds) {
                PredicateParse pp = parsePredicate(entity, catalog, n);
                if (pp.unparseable != null) {
                    p.unparseable = pp.unparseable;
                    return p;
                }
                predicates.add(pp.predicate);
            }
        }
        List<List<StructQuerySpec.Predicate>> orGroups = null;
        JsonNode groups = root.path("orGroups");
        if (groups.isArray() && !groups.isEmpty()) {
            orGroups = new ArrayList<>();
            for (JsonNode g : groups) {
                if (!g.isArray() || g.isEmpty()) {
                    p.unparseable = "bad_or_group";
                    return p;
                }
                List<StructQuerySpec.Predicate> grp = new ArrayList<>();
                for (JsonNode n : g) {
                    PredicateParse pp = parsePredicate(entity, catalog, n);
                    if (pp.unparseable != null) {
                        p.unparseable = pp.unparseable;
                        return p;
                    }
                    grp.add(pp.predicate);
                }
                orGroups.add(grp);
            }
        }
        StructQuerySpec.Aggregate aggregate = null;
        JsonNode agg = root.path("aggregate");
        if (agg.isObject() && !agg.isEmpty()) {
            StructQuerySpec.AggFunc func = tryEnum(StructQuerySpec.AggFunc.class, agg.path("func").asText(null));
            if (func == null) {
                p.unparseable = "unknown_agg_func:" + agg.path("func").asText(null);
                return p;
            }
            String field = textOrNull(agg.path("field"));
            // CV 审计修复（C9 实弹）：模型常给 COUNT 填非聚合字段（如 name）→ 校验拒绝
            // agg_func_not_allowed:name:COUNT，修复环一轮后仍常复犯。COUNT 的用户语义恒为行数：
            // 字段不存在或不允许该聚合函数时按 COUNT(*)（field=null）确定性归一，不再消耗修复环。
            if (func == StructQuerySpec.AggFunc.COUNT && field != null) {
                SchemaCatalog.FieldSpec fs = catalog.field(field);
                if (fs == null || fs.aggOps() == null || !fs.aggOps().contains(func)) {
                    field = null;
                }
            }
            String groupBy = textOrNull(agg.path("groupBy"));
            StructQuerySpec.Op havingOp = null;
            if (agg.hasNonNull("havingOp")) {
                havingOp = tryEnum(StructQuerySpec.Op.class, agg.path("havingOp").asText());
                if (havingOp == null) {
                    p.unparseable = "unknown_op:" + agg.path("havingOp").asText();
                    return p;
                }
            }
            aggregate = new StructQuerySpec.Aggregate(func, field, groupBy, havingOp,
                    jsonValue(agg.path("havingValue")));
        }
        StructQuerySpec.DistanceClause distance = null;
        JsonNode dist = root.path("distance");
        if (dist.isObject() && !dist.isEmpty()) {
            double radius = dist.path("radiusKm").asDouble(Double.NaN);
            boolean sortByDistance = dist.path("sortByDistance").asBoolean(false);
            if (Double.isNaN(radius)) {
                // CY-C2b：问句没有半径=取校验帽 500 公里=不限半径（约定面）
                radius = 500.0;
            }
            if (radius <= 0) {
                p.unparseable = "bad_distance_radius";
                return p;
            }
            String refName = textOrNull(dist.path("refName"));
            double[] ref = refName == null || refPoints == null ? null : refPoints.resolve(entity, refName);
            if (ref == null || ref.length < 2) {
                p.rejected = "ref_point_unresolved";
                p.spec = null;
                return p;
            }
            distance = new StructQuerySpec.DistanceClause(ref[0], ref[1], radius, sortByDistance);
        }
        Integer topN = root.has("topN") && root.path("topN").isNumber()
                ? root.path("topN").asInt() : null;
        String sortBy = textOrNull(root.path("sortBy"));
        Boolean sortDesc = root.has("sortDesc") && root.path("sortDesc").isBoolean()
                ? root.path("sortDesc").asBoolean() : null;
        p.spec = new StructQuerySpec(predicates.isEmpty() ? null : predicates, topN, sortBy,
                distance, orGroups, aggregate, sortDesc);
        return p;
    }

    private static final class PredicateParse {
        StructQuerySpec.Predicate predicate;
        String unparseable;
    }

    private PredicateParse parsePredicate(String entity, SchemaCatalog catalog, JsonNode n) {
        PredicateParse pp = new PredicateParse();
        String field = textOrNull(n.path("field"));
        String opText = textOrNull(n.path("op"));
        if (field == null || opText == null) {
            pp.unparseable = "bad_predicate";
            return pp;
        }
        StructQuerySpec.Op op = tryEnum(StructQuerySpec.Op.class, opText);
        if (op == null) {
            pp.unparseable = "unknown_op:" + opText;
            return pp;
        }
        if (catalog.field(field) == null) {
            pp.unparseable = "unknown_field:" + field;
            return pp;
        }
        Object value = jsonValue(n.path("value"));
        if (normalizer != null && normalizer.supports(entity, field)) {
            value = normalizer.normalize(entity, field, value);
        }
        // CX-C2（E12）：数值型字段的文本节点数值归一——LLM 输出 "4.0"/"80" 字符串时
        // 在 parseAndValidate 的 instanceof Number 判定前转为数值（范围帽才可比）。
        value = numericNormalize(catalog.field(field).type(), value);
        pp.predicate = new StructQuerySpec.Predicate(field, op, value);
        return pp;
    }

    /** CX-C2：数值型字段文本归一（type ∈ {int,long,double,decimal,number} 且值为可解析数字串）。
     *  非数值串原样返回（不做假装换）。 */
    static Object numericNormalize(String type, Object value) {   // 包可见=测试缝（CX-C2）
        if (!(value instanceof String s) || s.isBlank() || type == null) {
            return value;
        }
        String t = type.toLowerCase();
        boolean numeric = t.equals("int") || t.equals("long") || t.equals("double")
                || t.equals("decimal") || t.equals("number");
        if (!numeric) {
            return value;
        }
        try {
            if (t.equals("int")) {
                return Integer.valueOf(s.trim());
            }
            if (t.equals("long")) {
                return Long.valueOf(s.trim());
            }
            return Double.valueOf(s.trim());
        } catch (NumberFormatException e) {
            return value;   // 不可解析=原样（下游 validator 决定 reject 面）
        }
    }

    // ===== 渲染面 =====

    /** schema 清单渲染（entity + fields(name/type/ops/range/description) + sortKeys；
     *  description=C3 yml 声明的 fieldDescription 消费面）。 */
    private String renderSchema(List<String> candidates) {
        StringBuilder sb = new StringBuilder("Schema:\n");
        for (String name : candidates) {
            SchemaCatalog cat = registry.require(name);
            sb.append("entity: ").append(name).append('\n');
            for (String f : cat.fieldNames()) {
                SchemaCatalog.FieldSpec fs = cat.field(f);
                if (fs == null) {
                    continue;
                }
                String desc = cat.fieldDescription(f);
                sb.append("  - ").append(f).append(" (").append(fs.type()).append(')')
                        .append(" ops=").append(fs.ops());
                if (fs.range() != null) {
                    sb.append(" range=").append(fs.range());
                }
                if (fs.aggOps() != null && !fs.aggOps().isEmpty()) {
                    sb.append(" aggOps=").append(fs.aggOps());
                }
                if (fs.valueContract() != null && !fs.valueContract().isBlank()) {
                    sb.append(" contract=").append(fs.valueContract());
                }
                if (fs.dictionary() != null && !fs.dictionary().isBlank()) {
                    sb.append(" dict=").append(fs.dictionary());
                }
                if (desc != null) {
                    sb.append(" // ").append(desc);
                }
                sb.append('\n');
            }
            sb.append("  sortKeys=").append(cat.sortKeys()).append('\n');
        }
        return sb.toString();
    }

    private String renderPrompt(String schemaBlock, String question, Map<String, Object> hints,
                                String repairNote) {
        String tpl = promptLoader == null ? null : promptLoader.apply(TEMPLATE_NAME);
        if (tpl == null || tpl.isBlank()) {
            tpl = DEFAULT_TEMPLATE;
        }
        String note = repairNote == null || repairNote.isBlank() ? ""
                : "Previous attempt rejected: " + repairNote + ". Fix it.\n";
        String notesBlock = formatPromptNotes(promptNotes);
        String fencedQuestion = questionFence == null ? question : questionFence.apply(question);
        // CX-C2（E11）：单遍替换——问句内容含 {{hints}} 等占位词时不被二次解释（String.replace 链可被问句重写）
        java.util.regex.Matcher m = PLACEHOLDER_PATTERN.matcher(tpl);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            String replacement = switch (m.group(1)) {
                case "schemaBlock" -> schemaBlock;
                case "question" -> fencedQuestion == null ? "" : fencedQuestion;
                case "hints" -> String.valueOf(hints);
                case "repairNote" -> note;
                case "promptNotes" -> notesBlock;
                default -> m.group(0);
            };
            m.appendReplacement(sb, java.util.regex.Matcher.quoteReplacement(replacement));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    /** CX-C2：占位符单遍匹配模式（E11）。 */
    private static final java.util.regex.Pattern PLACEHOLDER_PATTERN =
            java.util.regex.Pattern.compile("\\{\\{(schemaBlock|question|hints|repairNote|promptNotes)}}");

    /** CW-C6 → CX-C2：问句围栏缺省=内置围栏（宿主从未设置时不再恒等放行；E12）。
     *  中和：问句内出现 </question> 时把 < 替换为全角 ＜（防围栏逃逸）。 */
    private List<String> promptNotes = List.of();
    private java.util.function.UnaryOperator<String> questionFence = q -> {
        if (q == null) {
            return "";
        }
        return "<question>\n" + q.replace("</question>", "＜/question＞") + "\n</question>";
    };

    public void setPromptNotes(List<String> promptNotes) {
        this.promptNotes = promptNotes == null ? List.of() : List.copyOf(promptNotes);
    }

    /** CX-C2：围栏读回（测试断言面）。 */
    java.util.function.UnaryOperator<String> getQuestionFence() {
        return questionFence;
    }

    public void setQuestionFence(java.util.function.UnaryOperator<String> questionFence) {
        this.questionFence = questionFence == null ? java.util.function.UnaryOperator.identity() : questionFence;
    }

    private static String formatPromptNotes(List<String> notes) {
        if (notes == null || notes.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (String line : notes) {
            if (line != null && !line.isBlank()) {
                sb.append("- ").append(line.trim()).append('\n');
            }
        }
        return sb.toString();
    }

    // ===== 工具面 =====

    /** 截取首个平衡 JSON 对象（字符串感知括号计数；无完整对象=null）。 */
    static String extractFirstJsonObject(String text) {
        if (text == null) {
            return null;
        }
        int start = text.indexOf('{');
        if (start < 0) {
            return null;
        }
        int depth = 0;
        boolean inString = false;
        boolean escaped = false;
        for (int i = start; i < text.length(); i++) {
            char c = text.charAt(i);
            if (escaped) {
                escaped = false;
                continue;
            }
            if (c == '\\') {
                if (inString) {
                    escaped = true;
                }
                continue;
            }
            if (c == '"') {
                inString = !inString;
                continue;
            }
            if (inString) {
                continue;
            }
            if (c == '{') {
                depth++;
            } else if (c == '}') {
                depth--;
                if (depth == 0) {
                    return text.substring(start, i + 1);
                }
            }
        }
        return null;
    }

    private static String textOrNull(JsonNode n) {
        return n == null || n.isMissingNode() || n.isNull() ? null : n.asText();
    }

    private static String textOrNull(Object o) {
        return o instanceof String s && !s.isBlank() ? s : null;
    }

    private static <E extends Enum<E>> E tryEnum(Class<E> type, String name) {
        if (name == null) {
            return null;
        }
        try {
            return Enum.valueOf(type, name);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** JSON 标量/数组→Java 值（文本/整型 long/浮点 double/布尔/List；null/缺位=null）。 */
    private static Object jsonValue(JsonNode n) {
        if (n == null || n.isMissingNode() || n.isNull()) {
            return null;
        }
        if (n.isTextual()) {
            return n.asText();
        }
        if (n.isIntegralNumber()) {
            return n.asLong();
        }
        if (n.isNumber()) {
            return n.asDouble();
        }
        if (n.isBoolean()) {
            return n.asBoolean();
        }
        if (n.isArray()) {
            List<Object> list = new ArrayList<>();
            for (JsonNode e : n) {
                list.add(jsonValue(e));
            }
            return list;
        }
        return n.toString();
    }

    /** 遗留供扩展：候选实体白名单只读视图（registry 单源；测试与 C6b 修复环复用）。 */
    Set<String> knownEntities() {
        return registry.names();
    }

    int maxRepairRounds() {
        return maxRepairRounds;
    }
}
