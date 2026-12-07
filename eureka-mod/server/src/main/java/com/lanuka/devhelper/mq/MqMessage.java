package com.lanuka.devhelper.mq;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * One in-memory message record. {@code physicalOffset} doubles as the
 * commitlog-style offset baked into the client-visible msgId.
 */
public class MqMessage {

    /** Serialized property string separator chars used by RocketMQ clients. */
    public static final char NAME_VALUE_SEPARATOR = '\u0001';
    public static final char PROPERTY_SEPARATOR = '\u0002';

    public String topic;
    public int queueId;
    public long queueOffset;
    /** Global monotonic commitlog-style offset; also baked into msgId. */
    public long physicalOffset;
    public byte[] body;
    public int flag;
    /** Carries the sender's sysFlag (compression bit must survive to PULL). */
    public int sysFlag;
    public long bornTimestamp;
    public long storeTimestamp;
    public int reconsumeTimes;
    public final Map<String, String> properties = new LinkedHashMap<>();

    public String getTag() {
        return properties.get("TAGS");
    }

    public String getKeys() {
        return properties.get("KEYS");
    }

    public static String serializeProperties(Map<String, String> props) {
        if (props == null || props.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : props.entrySet()) {
            if (sb.length() > 0) {
                sb.append(PROPERTY_SEPARATOR);
            }
            sb.append(e.getKey()).append(NAME_VALUE_SEPARATOR)
                    .append(e.getValue() == null ? "" : e.getValue());
        }
        return sb.toString();
    }

    public static LinkedHashMap<String, String> parseProperties(String s) {
        LinkedHashMap<String, String> map = new LinkedHashMap<>();
        if (s == null || s.isEmpty()) {
            return map;
        }
        for (String entry : s.split(String.valueOf(PROPERTY_SEPARATOR))) {
            if (entry.isEmpty()) {
                continue;
            }
            int idx = entry.indexOf(NAME_VALUE_SEPARATOR);
            if (idx > 0) {
                map.put(entry.substring(0, idx), entry.substring(idx + 1));
            }
        }
        return map;
    }

    public String bodyAsText(int maxChars) {
        if (body == null) {
            return "";
        }
        String s = new String(body, StandardCharsets.UTF_8);
        return s.length() <= maxChars ? s : s.substring(0, maxChars) + "...(" + s.length() + " chars)";
    }
}
