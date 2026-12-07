package com.lanuka.devhelper.mq;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * RocketMQ remoting protocol command header. The client decodes headers with
 * fastjson (1.2.69_noneautotype) into RemotingCommand via bean properties, so
 * the JSON field names emitted here must match exactly; Jackson output with
 * identical names is compatible.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public class RemotingCommand {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private int code;
    private String language = "JAVA";
    private int version;
    private int opaque;
    private int flag;
    private String remark;
    private Map<String, String> extFields;

    @JsonProperty("serializeTypeCurrentRPC")
    private String serializeTypeCurrentRPC = "JSON";

    public static RemotingCommand decode(byte[] headerBytes) throws IOException {
        return MAPPER.readValue(headerBytes, RemotingCommand.class);
    }

    public byte[] encodeHeader() throws IOException {
        return MAPPER.writeValueAsBytes(this);
    }

    /** Builds a response for {@code request}: echoes opaque/version, sets the RPC-type flag bit. */
    public static RemotingCommand responseTo(RemotingCommand request, int responseCode,
                                             Map<String, String> extFields, String remark) {
        RemotingCommand r = new RemotingCommand();
        r.code = responseCode;
        r.opaque = request.opaque;
        r.version = request.version;
        r.flag = request.flag | 1;
        r.extFields = extFields;
        r.remark = remark;
        return r;
    }

    public static RemotingCommand simpleResponseTo(RemotingCommand request, int responseCode) {
        return responseTo(request, responseCode, null, null);
    }

    public boolean isResponse() {
        return (flag & 1) == 1;
    }

    public String ext(String key) {
        return extFields == null ? null : extFields.get(key);
    }

    public long extLong(String key, long def) {
        String v = ext(key);
        if (v == null || v.isEmpty()) {
            return def;
        }
        try {
            return Long.parseLong(v.trim());
        } catch (NumberFormatException e) {
            return def;
        }
    }

    public int extInt(String key, int def) {
        return (int) extLong(key, def);
    }

    public int getCode() {
        return code;
    }

    public void setCode(int code) {
        this.code = code;
    }

    public String getLanguage() {
        return language;
    }

    public void setLanguage(String language) {
        this.language = language;
    }

    public int getVersion() {
        return version;
    }

    public void setVersion(int version) {
        this.version = version;
    }

    public int getOpaque() {
        return opaque;
    }

    public void setOpaque(int opaque) {
        this.opaque = opaque;
    }

    public int getFlag() {
        return flag;
    }

    public void setFlag(int flag) {
        this.flag = flag;
    }

    public String getRemark() {
        return remark;
    }

    public void setRemark(String remark) {
        this.remark = remark;
    }

    public Map<String, String> getExtFields() {
        return extFields;
    }

    public void setExtFields(Map<String, String> extFields) {
        this.extFields = extFields;
    }

    public String getSerializeTypeCurrentRPC() {
        return serializeTypeCurrentRPC;
    }

    public void setSerializeTypeCurrentRPC(String serializeTypeCurrentRPC) {
        this.serializeTypeCurrentRPC = serializeTypeCurrentRPC;
    }

    /** Small helper to build extFields inline (values stringified, as the wire format expects). */
    public static Map<String, String> fields(Object... kv) {
        Map<String, String> map = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) {
            map.put(String.valueOf(kv[i]), String.valueOf(kv[i + 1]));
        }
        return map;
    }

    public static byte[] utf8(String s) {
        return s == null ? new byte[0] : s.getBytes(StandardCharsets.UTF_8);
    }
}
