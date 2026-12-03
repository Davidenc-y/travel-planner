package com.travel.common.geo;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;
import org.yaml.snakeyaml.Yaml;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * CW-E7：景点类型口径单源（{@code travel.taxonomy.attraction-types}；
 * 缺省从 classpath {@code taxonomy/attraction-types.yml} 装载）。
 */
@Component
@ConfigurationProperties(prefix = "travel.taxonomy.attraction-types")
public class TypeTaxonomy {

    public static final String DEFAULT_RESOURCE = "/taxonomy/attraction-types.yml";

    public static class TypeEntry {
        private String code;
        private String label;
        private List<String> keywords = new ArrayList<>();
        private List<String> synonyms = new ArrayList<>();

        public String getCode() {
            return code;
        }

        public void setCode(String code) {
            this.code = code;
        }

        public String getLabel() {
            return label;
        }

        public void setLabel(String label) {
            this.label = label;
        }

        public List<String> getKeywords() {
            return keywords;
        }

        public void setKeywords(List<String> keywords) {
            this.keywords = keywords == null ? new ArrayList<>() : keywords;
        }

        public List<String> getSynonyms() {
            return synonyms;
        }

        public void setSynonyms(List<String> synonyms) {
            this.synonyms = synonyms == null ? new ArrayList<>() : synonyms;
        }
    }

    private List<TypeEntry> types = new ArrayList<>();

    private static volatile TypeTaxonomy DEFAULT_INSTANCE;

    public List<TypeEntry> getTypes() {
        return types;
    }

    public void setTypes(List<TypeEntry> types) {
        this.types = types == null ? new ArrayList<>() : types;
    }

    /** 有效条目列表：若未通过配置覆盖，则回退 classpath 默认清单。 */
    public List<TypeEntry> effectiveTypes() {
        if (types != null && !types.isEmpty()) {
            return types;
        }
        return loadDefault().getTypes();
    }

    public Map<String, List<String>> typeKeywords() {
        Map<String, List<String>> out = new LinkedHashMap<>();
        for (TypeEntry e : effectiveTypes()) {
            if (e.getCode() != null && !e.getCode().isBlank()) {
                out.put(e.getCode(), List.copyOf(e.getKeywords()));
            }
        }
        return Collections.unmodifiableMap(out);
    }

    public Map<String, String> typeLabels() {
        Map<String, String> out = new LinkedHashMap<>();
        for (TypeEntry e : effectiveTypes()) {
            if (e.getCode() != null && !e.getCode().isBlank() && e.getLabel() != null) {
                out.put(e.getCode(), e.getLabel());
            }
        }
        return Collections.unmodifiableMap(out);
    }

    public Map<String, List<String>> typeSynonyms() {
        Map<String, List<String>> out = new LinkedHashMap<>();
        for (TypeEntry e : effectiveTypes()) {
            if (e.getCode() != null && !e.getCode().isBlank()) {
                out.put(e.getCode(), List.copyOf(e.getSynonyms()));
            }
        }
        return Collections.unmodifiableMap(out);
    }

    public Set<String> codes() {
        Set<String> out = new LinkedHashSet<>();
        for (TypeEntry e : effectiveTypes()) {
            if (e.getCode() != null && !e.getCode().isBlank()) {
                out.add(e.getCode());
            }
        }
        return Collections.unmodifiableSet(out);
    }

    /** 静态默认装载（从 classpath {@code taxonomy/attraction-types.yml}）。 */
    @SuppressWarnings("unchecked")
    public static TypeTaxonomy loadDefault() {
        if (DEFAULT_INSTANCE != null) {
            return DEFAULT_INSTANCE;
        }
        synchronized (TypeTaxonomy.class) {
            if (DEFAULT_INSTANCE != null) {
                return DEFAULT_INSTANCE;
            }
            TypeTaxonomy tax = new TypeTaxonomy();
            try (InputStream in = TypeTaxonomy.class.getResourceAsStream(DEFAULT_RESOURCE)) {
                if (in == null) {
                    throw new IllegalStateException("Missing classpath resource: " + DEFAULT_RESOURCE);
                }
                Yaml yaml = new Yaml();
                Object loaded = yaml.load(in);
                if (loaded instanceof Map<?, ?> root) {
                    Object rawTypes = root.get("types");
                    if (rawTypes instanceof List<?> list) {
                        List<TypeEntry> entries = new ArrayList<>();
                        for (Object item : list) {
                            if (item instanceof Map<?, ?> m) {
                                TypeEntry e = new TypeEntry();
                                Object code = m.get("code");
                                Object label = m.get("label");
                                e.setCode(code == null ? null : String.valueOf(code));
                                e.setLabel(label == null ? null : String.valueOf(label));
                                if (m.get("keywords") instanceof List<?> kw) {
                                    e.setKeywords(kw.stream().map(String::valueOf).toList());
                                }
                                if (m.get("synonyms") instanceof List<?> syn) {
                                    e.setSynonyms(syn.stream().map(String::valueOf).toList());
                                }
                                entries.add(e);
                            }
                        }
                        tax.setTypes(entries);
                    }
                }
            } catch (Exception e) {
                throw new IllegalStateException("Failed to load " + DEFAULT_RESOURCE, e);
            }
            DEFAULT_INSTANCE = tax;
            return tax;
        }
    }
}
