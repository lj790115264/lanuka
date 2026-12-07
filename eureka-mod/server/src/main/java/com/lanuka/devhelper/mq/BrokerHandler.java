package com.lanuka.devhelper.mq;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.netty.channel.Channel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Broker side: send/pull/heartbeat/offsets/retry - the minimal request-code set
 * that rocketmq-client 4.9.x / 5.0.0 producers and push consumers actually use.
 */
public class BrokerHandler {

    private static final Logger log = LoggerFactory.getLogger(BrokerHandler.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();

    // Request codes
    public static final int SEND_MESSAGE = 10;
    public static final int SEND_MESSAGE_V2 = 310;
    public static final int PULL_MESSAGE = 11;
    public static final int QUERY_CONSUMER_OFFSET = 14;
    public static final int UPDATE_CONSUMER_OFFSET = 15;
    public static final int GET_MAX_OFFSET = 30;
    public static final int GET_MIN_OFFSET = 31;
    public static final int HEART_BEAT = 34;
    public static final int UNREGISTER_CLIENT = 35;
    public static final int CONSUMER_SEND_MSG_BACK = 36;
    public static final int GET_CONSUMER_LIST_BY_GROUP = 38;
    public static final int CHECK_CLIENT_CONFIG = 46;

    // Response codes
    public static final int RESPONSE_SUCCESS = 0;
    public static final int SYSTEM_ERROR = 1;
    public static final int REQUEST_CODE_NOT_SUPPORTED = 3;
    public static final int QUERY_NOT_FOUND = 22;
    public static final int PULL_NOT_FOUND = 19;
    public static final int PULL_OFFSET_MOVED = 21;

    /** RocketMQ 默认最大重试次数，超过后消息进 %DLQ%<group> 死信队列 */
    private static final int MAX_RECONSUME_TIMES = 16;

    /** Cap the actual suspend time so consumers never wait the full 15s for empty queues. */
    private static final long MAX_SUSPEND_MS = 2000;

    private final InMemoryMqBroker broker;
    private final ScheduledExecutorService scheduler;
    /** topic@queueId -> pending long polls awaiting a message. */
    private final Map<String, List<PendingPull>> pendingPulls = new ConcurrentHashMap<>();

    public BrokerHandler(InMemoryMqBroker broker, ScheduledExecutorService scheduler) {
        this.broker = broker;
        this.scheduler = scheduler;
        broker.addAppendListener(key -> wakePulls(key));
    }

    public void dispatch(Channel channel, RemotingServer.Decoded msg) {
        RemotingCommand req = msg.command;
        switch (req.getCode()) {
            case SEND_MESSAGE:
                handleSend(channel, req, msg.body);
                break;
            case SEND_MESSAGE_V2:
                handleSend(channel, unmapV2(req), msg.body);
                break;
            case PULL_MESSAGE:
                handlePull(channel, req);
                break;
            case HEART_BEAT:
                handleHeartbeat(channel, req, msg.body);
                break;
            case CHECK_CLIENT_CONFIG:
            case UNREGISTER_CLIENT:
                RemotingServer.respond(channel, RemotingCommand.simpleResponseTo(req, RESPONSE_SUCCESS), null);
                break;
            case GET_CONSUMER_LIST_BY_GROUP:
                handleGetConsumerList(channel, req);
                break;
            case QUERY_CONSUMER_OFFSET:
                handleQueryOffset(channel, req);
                break;
            case UPDATE_CONSUMER_OFFSET:
                handleUpdateOffset(channel, req);
                break;
            case GET_MAX_OFFSET:
            case GET_MIN_OFFSET:
                handleGetOffset(channel, req, req.getCode() == GET_MAX_OFFSET);
                break;
            case CONSUMER_SEND_MSG_BACK:
                handleSendMsgBack(channel, req);
                break;
            default:
                log.debug("[MQ-B] unhandled code {} from {}", req.getCode(), channel.remoteAddress());
                RemotingServer.respond(channel,
                        RemotingCommand.responseTo(req, REQUEST_CODE_NOT_SUPPORTED, null,
                                "devhelper broker: unsupported code " + req.getCode()),
                        null);
        }
    }

    // ------------------------------------------------------------------ send

    private void handleSend(Channel channel, RemotingCommand req, byte[] body) {
        try {
            String topic = req.ext("topic");
            if (topic == null || topic.isEmpty()) {
                RemotingServer.respond(channel,
                        RemotingCommand.responseTo(req, SYSTEM_ERROR, null, "topic is empty"), null);
                return;
            }
            int queueId = req.extInt("queueId", -1);
            int sysFlag = req.extInt("sysFlag", 0);
            int flag = req.extInt("flag", 0);
            Map<String, String> props = MqMessage.parseProperties(req.ext("properties"));
            props.putIfAbsent("UNIQ_KEY", java.util.UUID.randomUUID().toString().replace("-", ""));

            MqMessage stored = broker.send(topic, queueId, body, flag, sysFlag, props);
            Map<String, String> respFields = RemotingCommand.fields(
                    "msgId", broker.toMsgId(stored),
                    "queueId", stored.queueId,
                    "queueOffset", stored.queueOffset);
            RemotingServer.respond(channel, RemotingCommand.responseTo(req, RESPONSE_SUCCESS, respFields, null), null);
        } catch (Exception e) {
            log.warn("[MQ-B] send failed: {}", e.getMessage(), e);
            RemotingServer.respond(channel,
                    RemotingCommand.responseTo(req, SYSTEM_ERROR, null, "internal: " + e.getMessage()), null);
        }
    }

    /** V2 FastCodes header (single letters) mapped back to V1 names. */
    private RemotingCommand unmapV2(RemotingCommand req) {
        Map<String, String> ext = req.getExtFields() == null ? new HashMap<>() : req.getExtFields();
        Map<String, String> v1 = new HashMap<>();
        v1.put("producerGroup", ext.get("a"));
        v1.put("topic", ext.get("b"));
        v1.put("defaultTopic", ext.get("c"));
        v1.put("defaultTopicQueueNums", ext.get("d"));
        v1.put("queueId", ext.get("e"));
        v1.put("sysFlag", ext.get("f"));
        v1.put("bornTimestamp", ext.get("g"));
        v1.put("flag", ext.get("h"));
        v1.put("properties", ext.get("i"));
        v1.put("reconsumeTimes", ext.get("j"));
        v1.put("unitMode", ext.get("k"));
        v1.put("maxReconsumeTimes", ext.get("l"));
        v1.put("batch", ext.get("m"));
        RemotingCommand mapped = new RemotingCommand();
        mapped.setCode(req.getCode());
        mapped.setOpaque(req.getOpaque());
        mapped.setVersion(req.getVersion());
        mapped.setFlag(req.getFlag());
        mapped.setExtFields(v1);
        return mapped;
    }

    // ------------------------------------------------------------------ pull

    private void handlePull(Channel channel, RemotingCommand req) {
        String group = req.ext("consumerGroup");
        String topic = req.ext("topic");
        int queueId = req.extInt("queueId", 0);
        long queueOffset = req.extLong("queueOffset", 0);
        int maxMsgNums = req.extInt("maxMsgNums", 32);
        long suspendTimeout = req.extLong("suspendTimeoutMillis", 0);
        String subscription = req.ext("subscription");
        String expressionType = req.ext("expressionType");

        // 位点重置检查：消费者拉取位点超过重置点时，回退它重新消费
        Long reset = broker.consumeOffsetReset(group, topic, queueId, queueOffset);
        if (reset != null) {
            log.info("[MQ-B] offset reset active for {} @{}:{} -> rewind consumer to {}",
                    topic, group, queueId, reset);
            Map<Integer, TopicQueue> rq = broker.getOrCreateTopic(topic);
            TopicQueue rqueue = rq.get(queueId);
            respondPull(channel, req, PULL_OFFSET_MOVED,
                    reset, rqueue.getMinOffset(), rqueue.getMaxOffset());
            return;
        }

        Map<Integer, TopicQueue> queues = broker.getOrCreateTopic(topic);
        TopicQueue queue = queues.get(queueId);

        long minOffset = queue.getMinOffset();
        long maxOffset = queue.getMaxOffset();

        if (queueOffset > maxOffset) {
            respondPull(channel, req, PULL_OFFSET_MOVED, maxOffset, minOffset, maxOffset);
            return;
        }

        String tagExpr = "SQL92".equalsIgnoreCase(expressionType) ? "*" : subscription;
        List<MqMessage> messages = queue.slice(queueOffset, maxMsgNums, tagExpr);

        if (!messages.isEmpty()) {
            long nextBegin = messages.get(messages.size() - 1).queueOffset + 1;
            byte[] body = MessageBodyEncoder.encodeAll(broker, messages);
            respondPull(channel, req, RESPONSE_SUCCESS, nextBegin, minOffset, maxOffset, body);
            return;
        }

        // Empty: honor long polling - suspend briefly instead of answering instantly,
        // otherwise the push consumer re-pulls in a tight loop.
        if (suspendTimeout > 0 && channel.isActive()) {
            suspend(channel, req, topic, queueId, suspendTimeout);
            return;
        }
        respondPull(channel, req, PULL_NOT_FOUND, maxOffset, minOffset, maxOffset);
    }

    private void respondPull(Channel channel, RemotingCommand req, int code,
                             long nextBegin, long min, long max) {
        respondPull(channel, req, code, nextBegin, min, max, null);
    }

    private void respondPull(Channel channel, RemotingCommand req, int code,
                             long nextBegin, long min, long max, byte[] body) {
        Map<String, String> fields = RemotingCommand.fields(
                "nextBeginOffset", nextBegin,
                "minOffset", min,
                "maxOffset", max,
                "suggestWhichBrokerId", InMemoryMqBroker.MASTER_BROKER_ID);
        RemotingServer.respond(channel, RemotingCommand.responseTo(req, code, fields, null), body);
    }

    private void suspend(Channel channel, RemotingCommand req, String topic, int queueId, long suspendTimeout) {
        long waitMs = Math.min(suspendTimeout, MAX_SUSPEND_MS);
        String key = pullKey(topic, queueId);
        PendingPull pending = new PendingPull(channel, req, key);
        List<PendingPull> list = pendingPulls.computeIfAbsent(key, k -> new java.util.concurrent.CopyOnWriteArrayList<>());
        synchronized (list) {
            if (pending.done.get()) {
                return;
            }
            list.add(pending);
        }
        log.info("[MQ-B] pull suspended: {} opaque={} waitMs={}", key, req.getOpaque(), waitMs);
        ScheduledFuture<?> timeout = scheduler.schedule(() -> finish(pending, false), waitMs, TimeUnit.MILLISECONDS);
        pending.timeoutFuture = timeout;
    }

    /** Wake all suspended pulls for topic@queueId: they re-slice and answer immediately. */
    private void wakePulls(String key) {
        List<PendingPull> list = pendingPulls.get(key);
        if (list == null) {
            return;
        }
        List<PendingPull> toWake;
        synchronized (list) {
            if (list.isEmpty()) {
                return;
            }
            toWake = new ArrayList<>(list);
            list.clear();
        }
        for (PendingPull p : toWake) {
            finish(p, true);
        }
    }

    /** Re-evaluates a suspended pull now (woken or timed out) and answers once. */
    private void finish(PendingPull pending, boolean woken) {
        if (!pending.done.compareAndSet(false, true)) {
            return;
        }
        log.info("[MQ-B] suspended pull finishing: {} opaque={} woken={} channelActive={}",
                pending.key, pending.request.getOpaque(), woken, pending.channel.isActive());
        if (pending.timeoutFuture != null) {
            pending.timeoutFuture.cancel(false);
        }
        removePending(pending);

        RemotingCommand req = pending.request;
        String group = req.ext("consumerGroup");
        String topic = req.ext("topic");
        int queueId = req.extInt("queueId", 0);
        long queueOffset = req.extLong("queueOffset", 0);
        int maxMsgNums = req.extInt("maxMsgNums", 32);
        String subscription = req.ext("subscription");
        String expressionType = req.ext("expressionType");

        try {
            Long reset = broker.consumeOffsetReset(group, topic, queueId, queueOffset);
            if (reset != null) {
                Map<Integer, TopicQueue> rq = broker.getOrCreateTopic(topic);
                respondPull(pending.channel, req, PULL_OFFSET_MOVED,
                        reset, rq.get(queueId).getMinOffset(), rq.get(queueId).getMaxOffset());
                return;
            }
            Map<Integer, TopicQueue> queues = broker.getOrCreateTopic(topic);
            TopicQueue queue = queues.get(queueId);
            if (queue == null) {
                respondPull(pending.channel, req, PULL_NOT_FOUND, 0, 0, 0);
                return;
            }
            long minOffset = queue.getMinOffset();
            long maxOffset = queue.getMaxOffset();
            if (queueOffset > maxOffset) {
                respondPull(pending.channel, req, PULL_OFFSET_MOVED, maxOffset, minOffset, maxOffset);
                return;
            }
            String tagExpr = "SQL92".equalsIgnoreCase(expressionType) ? "*" : subscription;
            List<MqMessage> messages = queue.slice(queueOffset, maxMsgNums, tagExpr);
            if (!messages.isEmpty()) {
                long nextBegin = messages.get(messages.size() - 1).queueOffset + 1;
                byte[] body = MessageBodyEncoder.encodeAll(broker, messages);
                respondPull(pending.channel, req, RESPONSE_SUCCESS, nextBegin, minOffset, maxOffset, body);
                return;
            }
            // woken but already consumed by a competing request / tag mismatch: answer not-found
            respondPull(pending.channel, req, PULL_NOT_FOUND, maxOffset, minOffset, maxOffset);
        } catch (Exception e) {
            log.warn("[MQ-B] failed to finish suspended pull: {}", e.getMessage(), e);
            if (pending.channel.isActive()) {
                respondPull(pending.channel, req, PULL_NOT_FOUND, queueOffset, queueOffset, queueOffset);
            }
        }
    }

    private void removePending(PendingPull pending) {
        List<PendingPull> list = pendingPulls.get(pending.key);
        if (list != null) {
            synchronized (list) {
                list.remove(pending);
            }
        }
    }

    private static String pullKey(String topic, int queueId) {
        return topic + "@" + queueId;
    }

    private static final class PendingPull {
        final Channel channel;
        final RemotingCommand request;
        final String key;
        final AtomicBoolean done = new AtomicBoolean(false);
        volatile ScheduledFuture<?> timeoutFuture;

        PendingPull(Channel channel, RemotingCommand request, String key) {
            this.channel = channel;
            this.request = request;
            this.key = key;
        }
    }

    // ------------------------------------------------------------- heartbeat / clients

    private void handleHeartbeat(Channel channel, RemotingCommand req, byte[] body) {
        try {
            if (body != null && body.length > 0) {
                JsonNode root = MAPPER.readTree(body);
                String clientId = textOrNull(root, "clientID");
                JsonNode consumers = root.get("consumerDataSet");
                if (consumers != null && consumers.isArray()) {
                    for (JsonNode c : consumers) {
                        String group = textOrNull(c, "groupName");
                        Map<String, String> subs = new HashMap<>();
                        JsonNode subs0 = c.get("subscriptionDataSet");
                        if (subs0 != null && subs0.isArray()) {
                            for (JsonNode s : subs0) {
                                String t = textOrNull(s, "topic");
                                String sub = textOrNull(s, "subString");
                                if (t != null) {
                                    subs.put(t, sub == null ? "*" : sub);
                                }
                            }
                        }
                        broker.registerHeartbeat(clientId, group, subs);
                    }
                }
                // producers need no broker-side state
            }
            RemotingServer.respond(channel, RemotingCommand.simpleResponseTo(req, RESPONSE_SUCCESS), null);
        } catch (Exception e) {
            log.warn("[MQ-B] heartbeat parse failed: {}", e.getMessage());
            RemotingServer.respond(channel, RemotingCommand.simpleResponseTo(req, RESPONSE_SUCCESS), null);
        }
    }

    private void handleGetConsumerList(Channel channel, RemotingCommand req) {
        String group = req.ext("consumerGroup");
        List<String> ids = broker.getConsumerIds(group);
        String body = "{\"consumerIdList\":[";
        for (int i = 0; i < ids.size(); i++) {
            if (i > 0) {
                body += ",";
            }
            body += "\"" + ids.get(i).replace("\"", "") + "\"";
        }
        body += "]}";
        RemotingServer.respond(channel,
                RemotingCommand.responseTo(req, RESPONSE_SUCCESS, null, null),
                body.getBytes(StandardCharsets.UTF_8));
    }

    private void handleQueryOffset(Channel channel, RemotingCommand req) {
        String group = req.ext("consumerGroup");
        String topic = req.ext("topic");
        int queueId = req.extInt("queueId", 0);
        Long offset = broker.queryConsumerOffset(group, topic, queueId);
        if (offset == null) {
            RemotingServer.respond(channel,
                    RemotingCommand.responseTo(req, QUERY_NOT_FOUND, null, "no committed offset"), null);
            return;
        }
        RemotingServer.respond(channel,
                RemotingCommand.responseTo(req, RESPONSE_SUCCESS,
                        RemotingCommand.fields("offset", offset), null), null);
    }

    private void handleUpdateOffset(Channel channel, RemotingCommand req) {
        String group = req.ext("consumerGroup");
        String topic = req.ext("topic");
        int queueId = req.extInt("queueId", 0);
        long commitOffset = req.extLong("commitOffset", 0);
        broker.updateConsumerOffset(group, topic, queueId, commitOffset);
        RemotingServer.respond(channel, RemotingCommand.simpleResponseTo(req, RESPONSE_SUCCESS), null);
    }

    private void handleGetOffset(Channel channel, RemotingCommand req, boolean max) {
        String topic = req.ext("topic");
        int queueId = req.extInt("queueId", 0);
        long offset = 0;
        Map<Integer, TopicQueue> queues = broker.getTopic(topic);
        if (queues != null) {
            TopicQueue q = queues.get(queueId);
            if (q != null) {
                offset = max ? q.getMaxOffset() : q.getMinOffset();
            }
        }
        RemotingServer.respond(channel,
                RemotingCommand.responseTo(req, RESPONSE_SUCCESS,
                        RemotingCommand.fields("offset", offset), null), null);
    }

    /** RECONSUME_LATER support: re-append into %RETRY%<group> with RETRY_TOPIC set. */
    private void handleSendMsgBack(Channel channel, RemotingCommand req) {
        long offset = req.extLong("offset", -1);
        String group = req.ext("group");
        MqMessage original = broker.findByPhysicalOffset(offset);
        if (original == null || group == null) {
            RemotingServer.respond(channel,
                    RemotingCommand.responseTo(req, SYSTEM_ERROR, null,
                            original == null ? "message not found by offset" : "group is empty"), null);
            return;
        }

        int newReconsumeTimes = original.reconsumeTimes + 1;
        int maxRetry = req.extInt("maxReconsumeTimes", 0);
        if (maxRetry <= 0) {
            maxRetry = MAX_RECONSUME_TIMES; // RocketMQ default
        }

        String targetTopic;
        if (newReconsumeTimes > maxRetry) {
            // 超过最大重试次数：进死信队列 %DLQ%<group>，终止无限重试
            targetTopic = "%DLQ%" + group;
            log.warn("[MQ-B] message {} exceeded max reconsume {} -> dead letter topic {}",
                    broker.toMsgId(original), maxRetry, targetTopic);
        } else {
            targetTopic = "%RETRY%" + group;
            log.info("[MQ-B] message {} requeued for retry #{} -> {}",
                    broker.toMsgId(original), newReconsumeTimes, targetTopic);
        }

        Map<String, String> retryProps = new HashMap<>(original.properties);
        retryProps.put("RETRY_TOPIC", original.topic);
        retryProps.put("RETRY_TAG", original.getTag() == null ? "" : original.getTag());
        retryProps.put("RECONSUME_TIMES", String.valueOf(newReconsumeTimes));
        MqMessage retry = broker.send(targetTopic, 0, original.body, original.flag,
                original.sysFlag & ~1, // clear compression bit: stored body is raw
                retryProps);
        retry.reconsumeTimes = newReconsumeTimes;
        RemotingServer.respond(channel, RemotingCommand.simpleResponseTo(req, RESPONSE_SUCCESS), null);
    }

    private static String textOrNull(JsonNode node, String field) {
        JsonNode v = node.get(field);
        return v == null || v.isNull() ? null : v.asText();
    }
}
