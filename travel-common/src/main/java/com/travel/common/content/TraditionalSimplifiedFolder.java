package com.travel.common.content;

/**
 * CK-D4：繁→简 1:1 折叠。表资源 gt2s/t2s.txt（行式 "繁<TAB>简"，# 注释行忽略）；
 * 执行器誊写 50 行样例，全表=审计段 H-3 程序化生成。仅替换不增删=长度保持。
 */
public final class TraditionalSimplifiedFolder implements com.agentic.framework.core.content.CharFolder {

    private final char[] from;
    private final char[] to;

    public TraditionalSimplifiedFolder() {
        this("gt2s/t2s.txt");
    }

    TraditionalSimplifiedFolder(String resource) {
        java.util.List<Character> f = new java.util.ArrayList<>();
        java.util.List<Character> t = new java.util.ArrayList<>();
        try (java.io.InputStream in = getClass().getClassLoader().getResourceAsStream(resource)) {
            if (in == null) {
                throw new IllegalStateException("CK-D4: missing resource " + resource);
            }
            String all = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            for (String line : all.split("\n")) {
                line = line.trim();
                if (line.isEmpty() || line.startsWith("#")) {
                    continue;
                }
                String[] p = line.split("\t");
                if (p.length == 2 && p[0].length() == 1 && p[1].length() == 1) {
                    f.add(p[0].charAt(0));
                    t.add(p[1].charAt(0));
                }
            }
        } catch (java.io.IOException e) {
            throw new IllegalStateException("CK-D4: load " + resource, e);
        }
        this.from = new char[f.size()];
        this.to = new char[t.size()];
        for (int i = 0; i < from.length; i++) {
            from[i] = f.get(i);
            to[i] = t.get(i);
        }
    }

    @Override
    public String fold(String s) {
        if (from.length == 0 || s == null || s.isEmpty()) {
            return s;
        }
        char[] cs = s.toCharArray();
        boolean hit = false;
        for (int i = 0; i < cs.length; i++) {
            for (int k = 0; k < from.length; k++) {
                if (cs[i] == from[k]) {
                    cs[i] = to[k];
                    hit = true;
                    break;
                }
            }
        }
        return hit ? new String(cs) : s;
    }
}
