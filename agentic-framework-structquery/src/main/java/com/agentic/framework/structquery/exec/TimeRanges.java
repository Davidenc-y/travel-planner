package com.agentic.framework.structquery.exec;

import java.util.List;

/** CX-C1：时间段覆盖判定单源（多时段、跨午夜、认 24:00）。格式参数全部来自 schema 声明；
 *  缺省=通用 HH:mm-HH:mm 以 ; 分隔（实现体自 CoversPostFilter 逐字搬运，字面量改参数）。 */
public final class TimeRanges {

    private TimeRanges() {}

    public static final List<String> DEFAULT_SEG_SEPS = List.of(";", "；", ",", "，");
    public static final List<String> DEFAULT_RANGE_SEPS = List.of("-", "~", "—", "–", "至", "到");

    /** 解析请求窗口（"HH:mm,HH:mm" 优先；否则按 DEFAULT_RANGE_SEPS 逐个试切两段）。 */
    public static int[] parseWindow(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String s = raw.trim();
        String[] parts = s.contains(",") ? s.split(",", 2) : splitByFirst(s, DEFAULT_RANGE_SEPS);
        if (parts == null || parts.length != 2) {
            return null;
        }
        int a = parseMinutes(parts[0].trim());
        int b = parseMinutes(parts[1].trim());
        if (a < 0 || b < 0) {
            return null;
        }
        return new int[]{a, b};
    }

    /** rangeText 的开放时段是否覆盖请求窗口 [reqStart, reqEnd]（分钟）。 */
    public static boolean covers(String rangeText, int reqStart, int reqEnd,
                                 List<String> allDayValues,
                                 List<String> segmentSeparators,
                                 List<String> rangeSeparators) {
        if (rangeText == null || rangeText.isBlank()) {
            return false;
        }
        String t = rangeText.trim();
        List<String> allDay = allDayValues == null ? List.of() : allDayValues;
        for (String marker : allDay) {
            if (t.equals(marker)) {
                return true;
            }
        }
        List<String> segSeps = segmentSeparators == null ? DEFAULT_SEG_SEPS : segmentSeparators;
        List<String> rngSeps = rangeSeparators == null ? DEFAULT_RANGE_SEPS : rangeSeparators;
        String[] segments = splitByFirstAll(t, segSeps);
        for (String seg : segments) {
            int[] win = parseSegment(seg.trim(), rngSeps);
            if (win == null) {
                continue;
            }
            int s = win[0];
            int e = win[1];
            if (e >= s) {
                if (reqEnd >= reqStart && s <= reqStart && e >= reqEnd) {
                    return true;
                }
            } else {
                // 跨午夜时段 [s, 1440) U [0, e]
                if (reqEnd >= reqStart) {
                    if (reqStart >= s || reqEnd <= e) {
                        return true;
                    }
                } else {
                    if (reqStart >= s && reqEnd <= e) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /** 单段解析（"HH:mm<sep>HH:mm"；取第一个命中的分隔符切两段）。 */
    static int[] parseSegment(String seg, List<String> rangeSeps) {
        String[] parts = splitByFirst(seg, rangeSeps);
        if (parts == null || parts.length != 2) {
            return null;
        }
        int a = parseMinutes(parts[0].trim());
        int b = parseMinutes(parts[1].trim());
        if (a < 0 || b < 0) {
            return null;
        }
        return new int[]{a, b};
    }

    private static int parseMinutes(String hhmm) {
        int colon = hhmm.indexOf(':');
        if (colon <= 0 || colon == hhmm.length() - 1) {
            return -1;
        }
        try {
            int h = Integer.parseInt(hhmm.substring(0, colon));
            int m = Integer.parseInt(hhmm.substring(colon + 1));
            if (h == 24 && m == 0) {
                return 1440;
            }
            if (h < 0 || h > 23 || m < 0 || m > 59) {
                return -1;
            }
            return h * 60 + m;
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /** 按分隔符列表顺序找第一个在串中出现的分隔符，切两段；无命中=null。 */
    private static String[] splitByFirst(String s, List<String> seps) {
        for (String sep : seps) {
            int idx = s.indexOf(sep);
            if (idx > 0) {
                return new String[]{s.substring(0, idx), s.substring(idx + sep.length())};
            }
        }
        return null;
    }

    /** 按分隔符列表全部切分（等价于字符类 split 的多分隔符版；保留原逐段次序）。 */
    private static String[] splitByFirstAll(String s, List<String> segSeps) {
        // 多时段串的分隔符在串内可能混用（";," 等）——先按字符级扫描切分
        java.util.List<String> out = new java.util.ArrayList<>();
        int start = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            for (String sep : segSeps) {
                if (sep.length() == 1 && sep.charAt(0) == c) {
                    out.add(s.substring(start, i));
                    start = i + 1;
                    break;
                }
            }
        }
        out.add(s.substring(start));
        return out.toArray(new String[0]);
    }
}
