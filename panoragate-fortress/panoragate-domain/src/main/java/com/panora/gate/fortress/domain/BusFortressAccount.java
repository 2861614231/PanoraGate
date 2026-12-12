package com.panora.gate.fortress.domain;

import org.apache.commons.lang3.builder.ToStringBuilder;
import org.apache.commons.lang3.builder.ToStringStyle;
import com.panora.gate.common.annotation.Excel;
import com.panora.gate.common.core.domain.BaseEntity;

/**
 * 资产堡垒机账户对象 bus_fortress_account
 * 
 * @author ruoyi
 * @date 2025-04-01
 */
@com.fasterxml.jackson.annotation.JsonIgnoreProperties({"password","secretKey","parameter","paramJson","paramPlainJson","accountParams"})
public class BusFortressAccount extends BaseEntity
{
    private static final long serialVersionUID = 1L;

    /** $column.columnComment */
    private String id;


    /** 应用id/组件id */
    @Excel(name = "资产组件应用关联id")
    private String assetComponentAssocId;

    /** 堡垒机本地连接入口ID。 */
    private String fortressEndpointId;

    private String fortressAssetId;
    private Boolean shared;

    public String getFortressAssetId() { return fortressAssetId; }
    public void setFortressAssetId(String fortressAssetId) { this.fortressAssetId = fortressAssetId; }
    public Boolean getShared() { return shared; }
    public void setShared(Boolean shared) { this.shared = shared; }


    /** 账户 */
    @Excel(name = "账户")
    private String account;

    /** 密码 */
    private String password;

    /** 秘钥 */
    private String secretKey;

    /** 参数(json格式) */
    private String parameter;

    /** 按协议的连接参数（JSON，SM4 密文落库；展示/使用时解密为明文） */
    private String paramJson;

    /** 参数结构版本（对应协议 schema 的 version） */
    private String paramSchemaVersion;

    /** 展示用：连接参数摘要（解密后按协议 schema 生成，不落库） */
    private String paramSummary;

    /** 展示用：解密后的明文参数 JSON（仅单条查询回填编辑表单，不落库） */
    private String paramPlainJson;

    /** 展示用：所属入口的协议（不落库） */
    private String protocol;

    /** 展示用：解密后的连接参数（仅部分接口下发，用于运维弹窗回显；不落库） */
    private java.util.Map<String, Object> accountParams;

    public java.util.Map<String, Object> getAccountParams() {
        return accountParams;
    }

    public void setAccountParams(java.util.Map<String, Object> accountParams) {
        this.accountParams = accountParams;
    }

    public String getParamJson() {
        return paramJson;
    }

    public void setParamJson(String paramJson) {
        this.paramJson = paramJson;
    }

    public String getParamSchemaVersion() {
        return paramSchemaVersion;
    }

    public void setParamSchemaVersion(String paramSchemaVersion) {
        this.paramSchemaVersion = paramSchemaVersion;
    }

    public String getParamSummary() {
        return paramSummary;
    }

    public void setParamSummary(String paramSummary) {
        this.paramSummary = paramSummary;
    }

    public String getParamPlainJson() {
        return paramPlainJson;
    }

    public void setParamPlainJson(String paramPlainJson) {
        this.paramPlainJson = paramPlainJson;
    }

    public String getProtocol() {
        return protocol;
    }

    public void setProtocol(String protocol) {
        this.protocol = protocol;
    }

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

//    public String getAssetAppComId() {
//        return assetAppComId;
//    }
//
//    public void setAssetAppComId(String assetAppComId) {
//        this.assetAppComId = assetAppComId;
//    }

    public String getAccount()
    {
        return account;
    }

    public void setAccount(String account)
    {
        this.account = account;
    }

    public String getPassword()
    {
        return password;
    }

    public void setPassword(String password)
    {
        this.password = password;
    }

    public String getSecretKey()
    {
        return secretKey;
    }

    public void setSecretKey(String secretKey)
    {
        this.secretKey = secretKey;
    }

    public String getParameter()
    {
        return parameter;
    }

    public void setParameter(String parameter)
    {
        this.parameter = parameter;
    }

    public String getAssetComponentAssocId() {
        return assetComponentAssocId;
    }

    public void setAssetComponentAssocId(String assetComponentAssocId) {
        this.assetComponentAssocId = assetComponentAssocId;
    }

    public String getFortressEndpointId() {
        return fortressEndpointId;
    }

    public void setFortressEndpointId(String fortressEndpointId) {
        this.fortressEndpointId = fortressEndpointId;
    }

    @Override public String toString() { return "BusFortressAccount[redacted]"; }

}
