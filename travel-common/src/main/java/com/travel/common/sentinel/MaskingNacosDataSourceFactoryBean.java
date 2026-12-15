package com.travel.common.sentinel;

import com.alibaba.csp.sentinel.datasource.nacos.NacosDataSource;
import com.alibaba.nacos.api.PropertyKeyConst;

/** CY-D3（E-18）：只把上游工厂 bean 构造的 Properties 换成 toString 遮蔽版；键集合与上游 getObject() 逐键一致。 */
public class MaskingNacosDataSourceFactoryBean
        extends com.alibaba.cloud.sentinel.datasource.factorybean.NacosDataSourceFactoryBean {

    @Override
    public NacosDataSource getObject() throws Exception {
        MaskedNacosProperties p = new MaskedNacosProperties();
        if (!org.springframework.util.StringUtils.isEmpty(getServerAddr())) {
            p.setProperty(PropertyKeyConst.SERVER_ADDR, getServerAddr());
        } else {
            p.setProperty(PropertyKeyConst.ENDPOINT, getEndpoint());
        }
        if (!org.springframework.util.StringUtils.isEmpty(getContextPath())) {
            p.setProperty(PropertyKeyConst.CONTEXT_PATH, getContextPath());
        }
        if (!org.springframework.util.StringUtils.isEmpty(getAccessKey())) {
            p.setProperty(PropertyKeyConst.ACCESS_KEY, getAccessKey());
        }
        if (!org.springframework.util.StringUtils.isEmpty(getSecretKey())) {
            p.setProperty(PropertyKeyConst.SECRET_KEY, getSecretKey());
        }
        if (!org.springframework.util.StringUtils.isEmpty(getNamespace())) {
            p.setProperty(PropertyKeyConst.NAMESPACE, getNamespace());
        }
        if (!org.springframework.util.StringUtils.isEmpty(getUsername())) {
            p.setProperty(PropertyKeyConst.USERNAME, getUsername());
        }
        if (!org.springframework.util.StringUtils.isEmpty(getPassword())) {
            p.setProperty(PropertyKeyConst.PASSWORD, getPassword());
        }
        return new NacosDataSource(p, getGroupId(), getDataId(), getConverter());
    }
}
