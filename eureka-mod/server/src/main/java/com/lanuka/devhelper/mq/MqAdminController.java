package com.lanuka.devhelper.mq;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Admin API for the message-queue module: manual sending, topic browsing,
 * consumer group offsets. Mirrors what the wire protocol serves so developers
 * can eyeball exactly what clients see.
 */
@RestController
@RequestMapping("/admin/api/mq")
public class MqAdminController {

    private static final org.slf4j.Logger log =
            org.slf4j.LoggerFactory.getLogger(MqAdminController.class);

    private final MqBrokerBootstrap bootstrap;

    public MqAdminController(MqBrokerBootstrap bootstrap) {
        this.bootstrap = bootstrap;
    }

    @GetMapping("/status")
    public Map<String, Object> status() {
        Map<String, Object> result = new LinkedHashMap<>();
        MqBrokerBootstrap.BrokerRuntime rt = bootstrap.current();
        result.put("enabled", true);
        result.put("started", rt != null);
        if (rt == null) {
            return result;
        }
        result.put("nameserverPort", rt.nameserverPort);
        result.put("brokerPort", rt.broker.getBrokerPort());
        result.put("brokerName", rt.broker.getBrokerName());
        result.put("brokerAddress", rt.broker.brokerAddress());
        result.put("topicCount", rt.broker.getTopics().size());
        result.put("retainedMessages", rt.broker.totalRetainedMessages());
        result.put("consumerGroupCount", rt.broker.getConsumerGroups().size());
        return result;
    }

    @GetMapping("/topics")
    public Object topics() {
        MqBrokerBootstrap.BrokerRuntime rt = requireRuntime();
        if (rt == null) {
            return notStarted();
        }
        List<Map<String, Object>> topics = new ArrayList<>();
        for (Map.Entry<String, Map<Integer, TopicQueue>> e : rt.broker.getTopics().entrySet()) {
            Map<String, Object> t = new LinkedHashMap<>();
            t.put("name", e.getKey());
            t.put("queueCount", e.getValue().size());

            List<Map<String, Object>> queues = new ArrayList<>();
            long retained = 0;
            long backlog = 0;
            for (TopicQueue q : e.getValue().values()) {
                Map<String, Object> qj = new LinkedHashMap<>();
                qj.put("queueId", q.getQueueId());
                qj.put("minOffset", q.getMinOffset());
                qj.put("maxOffset", q.getMaxOffset());
                qj.put("retained", q.getRetainedCount());
                retained += q.getRetainedCount();
                queues.add(qj);
            }

            List<Map<String, Object>> groups = new ArrayList<>();
            for (String group : rt.broker.getConsumerGroups()) {
                Map<String, Map<Integer, Long>> offsets = rt.broker.getGroupOffsets(group);
                Map<Integer, Long> committed = offsets.getOrDefault(e.getKey(), new LinkedHashMap<>());
                if (committed.isEmpty()) {
                    continue;
                }
                Map<String, Object> gj = new LinkedHashMap<>();
                gj.put("group", group);
                long groupBacklog = 0;
                List<Map<String, Object>> perQueue = new ArrayList<>();
                for (TopicQueue q : e.getValue().values()) {
                    Long off = committed.get(q.getQueueId());
                    long committedVal = off == null ? 0 : off;
                    long diff = q.getMaxOffset() - committedVal;
                    if (diff > 0) {
                        groupBacklog += diff;
                    }
                    Map<String, Object> one = new LinkedHashMap<>();
                    one.put("queueId", q.getQueueId());
                    one.put("committed", committedVal);
                    one.put("maxOffset", q.getMaxOffset());
                    one.put("backlog", diff);
                    perQueue.add(one);
                }
                gj.put("queues", perQueue);
                gj.put("backlog", groupBacklog);
                backlog += groupBacklog;
                groups.add(gj);
            }

            t.put("queues", queues);
            t.put("retained", retained);
            t.put("consumerGroups", groups);
            t.put("backlog", backlog);
            topics.add(t);
        }
        return topics;
    }

    @PostMapping("/send")
    public Object send(@RequestBody Map<String, Object> body) {
        MqBrokerBootstrap.BrokerRuntime rt = requireRuntime();
        if (rt == null) {
            return notStarted();
        }
        String topic = str(body.get("topic"));
        String messageBody = str(body.get("body"));
        if (topic == null || topic.isEmpty()) {
            return badRequest("topic is required");
        }
        if (messageBody == null) {
            messageBody = "";
        }
        int queueId = body.get("queueId") == null ? -1 : Integer.parseInt(String.valueOf(body.get("queueId")));

        Map<String, String> props = new LinkedHashMap<>();
        String tag = str(body.get("tag"));
        String key = str(body.get("key"));
        if (tag != null && !tag.isEmpty()) {
            props.put("TAGS", tag);
        }
        if (key != null && !key.isEmpty()) {
            props.put("KEYS", key);
        }
        props.put("SOURCE", "devhelper-manual");

        MqMessage stored = rt.broker.send(topic, queueId, messageBody.getBytes(java.nio.charset.StandardCharsets.UTF_8),
                0, 0, props);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("msgId", rt.broker.toMsgId(stored));
        result.put("topic", stored.topic);
        result.put("queueId", stored.queueId);
        result.put("queueOffset", stored.queueOffset);
        return result;
    }

    @GetMapping("/messages")
    public Object messages(@RequestParam String topic,
                           @RequestParam(defaultValue = "0") int queueId,
                           @RequestParam(defaultValue = "20") int limit) {
        MqBrokerBootstrap.BrokerRuntime rt = requireRuntime();
        if (rt == null) {
            return notStarted();
        }
        Map<Integer, TopicQueue> queues = rt.broker.getTopic(topic);
        if (queues == null) {
            return badRequest("unknown topic: " + topic);
        }
        TopicQueue q = queues.get(queueId);
        if (q == null) {
            return badRequest("unknown queueId: " + queueId);
        }
        List<Map<String, Object>> list = new ArrayList<>();
        for (MqMessage m : q.peekLatest(Math.min(Math.max(limit, 1), 500))) {
            Map<String, Object> mj = new LinkedHashMap<>();
            mj.put("queueOffset", m.queueOffset);
            mj.put("msgId", rt.broker.toMsgId(m));
            mj.put("tags", m.getTag());
            mj.put("keys", m.getKeys());
            mj.put("bornTimestamp", m.bornTimestamp);
            mj.put("bodyBytes", m.body == null ? 0 : m.body.length);
            mj.put("body", m.bodyAsText(1000));
            mj.put("properties", m.properties);
            list.add(mj);
        }
        return list;
    }

    @DeleteMapping("/topics/{topic}")
    public Object clearTopic(@PathVariable String topic) {
        MqBrokerBootstrap.BrokerRuntime rt = requireRuntime();
        if (rt == null) {
            return notStarted();
        }
        boolean cleared = rt.broker.clearTopic(topic);
        if (!cleared) {
            return notFound("unknown topic: " + topic);
        }
        Map<String,Object> r = new LinkedHashMap<>(); r.put("cleared", topic); return r;
    }

    /**
     * 重新推送一条已保留的消息：按 (topic, queueId, queueOffset) 定位原消息，
     * 原样重新入队（默认由轮询器重新选队，避免落到没有消费者的队列）。
     */
    @PostMapping("/redeliver")
    public Object redeliver(@RequestBody Map<String, Object> body) {
        MqBrokerBootstrap.BrokerRuntime rt = requireRuntime();
        if (rt == null) {
            return notStarted();
        }
        String topic = str(body.get("topic"));
        String queueIdStr = str(body.get("queueId"));
        String offsetStr = str(body.get("queueOffset"));
        if (topic == null || queueIdStr == null || offsetStr == null) {
            return badRequest("topic, queueId, queueOffset are required");
        }
        int queueId;
        long offset;
        try {
            queueId = Integer.parseInt(queueIdStr.trim());
            offset = Long.parseLong(offsetStr.trim());
        } catch (NumberFormatException e) {
            return badRequest("queueId/queueOffset must be numbers");
        }
        MqMessage original = rt.broker.getMessage(topic, queueId, offset);
        if (original == null) {
            return notFound("message not found (topic=" + topic + ", queue=" + queueId
                    + ", offset=" + offset + ") - it may have been evicted");
        }

        // 重投目标队列：body 里可选 targetQueueId，缺省 -1 轮询（落到有消费者的队列）
        int targetQueueId = -1;
        String target = str(body.get("targetQueueId"));
        if (target != null && !target.isEmpty()) {
            targetQueueId = Integer.parseInt(target.trim());
        }

        Map<String, String> props = new LinkedHashMap<>(original.properties);
        props.put("REDELIVERED", "true");
        props.put("REDELIVERED_FROM_OFFSET", String.valueOf(original.queueOffset));

        MqMessage resent = rt.broker.send(topic, targetQueueId, original.body, original.flag,
                original.sysFlag, props);
        resent.reconsumeTimes = original.reconsumeTimes;
        Map<String, Object> result = new LinkedHashMap<>();
        Map<String, Object> originalRef = new LinkedHashMap<>();
        originalRef.put("queueId", original.queueId);
        originalRef.put("queueOffset", original.queueOffset);
        result.put("original", originalRef);
        result.put("msgId", rt.broker.toMsgId(resent));
        result.put("queueId", resent.queueId);
        result.put("queueOffset", resent.queueOffset);
        log.info("[MQ] message redelivered: {}:{} -> {}:{} (new msgId {})",
                topic, original.queueOffset, topic, resent.queueOffset, result.get("msgId"));
        return result;
    }

    @GetMapping("/consumers")
    public Object consumers() {
        MqBrokerBootstrap.BrokerRuntime rt = requireRuntime();
        if (rt == null) {
            return notStarted();
        }
        List<Map<String, Object>> list = new ArrayList<>();
        for (String group : rt.broker.getConsumerGroups()) {
            Map<String, Object> gj = new LinkedHashMap<>();
            gj.put("group", group);
            gj.put("clientIds", rt.broker.getConsumerClientsOf(group));
            gj.put("subscriptions", rt.broker.getGroupSubscriptions(group));
            gj.put("committedOffsets", rt.broker.getGroupOffsets(group));
            list.add(gj);
        }
        return list;
    }

    // ------------------------------------------------------------ helpers

    private MqBrokerBootstrap.BrokerRuntime requireRuntime() {
        return bootstrap.current();
    }

    private ResponseEntity<Object> notStarted() {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(errorBody("MQ module not started (disabled or failed to bind ports)"));
    }

    private ResponseEntity<Object> badRequest(String message) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(errorBody(message));
    }

    private ResponseEntity<Object> notFound(String message) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(errorBody(message));
    }

    private static Map<String, Object> errorBody(String message) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("error", message);
        return m;
    }

    private static String str(Object o) {
        return o == null ? null : String.valueOf(o);
    }
}
