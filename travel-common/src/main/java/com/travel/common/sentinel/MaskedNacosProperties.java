package com.travel.common.sentinel;

import java.util.Properties;

/** CY-D3（E-18）：toString 遮蔽的 Properties——上游 NacosDataSource 每次收到规则推送都会把 properties 整包打进
 *  sentinel-record.log；本类只改 toString，getProperty 等读取语义不变（登录行为零变化）。 */
public class MaskedNacosProperties extends Properties {

    private static final long serialVersionUID = 1L;

    private static final String[] MASKED = {"password", "secretKey", "accessKey", "secret-key", "access-key"};

    @Override
    public synchronized String toString() {
        StringBuilder sb = new StringBuilder("{");
        boolean first = true;
        for (java.util.Map.Entry<Object, Object> e : entrySet()) {
            if (!first) {
                sb.append(", ");
            }
            first = false;
            sb.append(e.getKey()).append('=').append(isMasked(String.valueOf(e.getKey())) ? "***" : e.getValue());
        }
        return sb.append('}').toString();
    }

    private static boolean isMasked(String key) {
        for (String m : MASKED) {
            if (key.endsWith(m)) {
                return true;
            }
        }
        return false;
    }
}
