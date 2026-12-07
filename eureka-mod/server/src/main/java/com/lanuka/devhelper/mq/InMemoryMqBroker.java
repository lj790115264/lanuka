package com.lanuka.devhelper.mq;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.InetAddress;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * The in-memory topic/message/offset registry shared by the broker and the admin API.
 * Topics auto-vivify with the given queue count; queues are bounded rings.
 */
public class InMemoryMqBroker {

    private static final Logger log = LoggerFactory.getLogger(InMemoryMqBroker.class);

    public static final long MASTER_BROKER_ID = 0L;

    private final String brokerName;
    private final int brokerPort;
    private final int maxMessagesPerQueue;
    private final int queueCount;

    /** topic -> (queueId -> TopicQueue) */
    private final Map<String, Map<Integer, TopicQueue>> topics = new ConcurrentHashMap<>();
    /** group -> (clientId set) */
    private final Map<String, Set<String>> consumerClients = new ConcurrentHashMap<>();
    /** group -> (topic -> (queueId -> committed offset)) */
    private final Map<String, Map<String, Map<Integer, Long>>> committedOffsets = new ConcurrentHashMap<>();
    /** group -> (topic -> subString) as reported by heartbeats */
    private final Map<String, Map<String, String>> consumerSubscriptions = new ConcurrentHashMap<>();

    private final AtomicLong physicalOffsetGen = new AtomicLong(0);
    private final AtomicLong rrQueuePicker = new AtomicLong(0);

    /** storeHost baked into every msgId */
    private final byte[] storeHostIp;
    private final int storeHostPort;

    /** commitlog-style physical offset -> message, for CONSUMER_SEND_MSG_BACK lookup */
    private final Map<Long, MqMessage> byPhysicalOffset = new ConcurrentHashMap<>();

    /** listeners notified (topic, queueId) when a message is appended - wakes long polls */
    private final List<Consumer<String>> appendListeners = new ArrayList<>();

    public InMemoryMqBroker(String brokerName, int brokerPort, int maxMessagesPerQueue, int queueCount) {
        this.brokerName = brokerName;
        this.brokerPort = brokerPort;
        this.maxMessagesPerQueue = maxMessagesPerQueue;
        this.queueCount = Math.max(1, queueCount);
        byte[] ip;
        try {
            ip = InetAddress.getByName("127.0.0.1").getAddress(); // 4 bytes
        } catch (Exception e) {
            ip = new byte[]{127, 0, 0, 1};
        }
        this.storeHostIp = ip;
        this.storeHostPort = brokerPort;
    }

    // ------------------------------------------------------------------ topics

    public synchronized Map<Integer, TopicQueue> getOrCreateTopic(String topic) {
        return topics.computeIfAbsent(topic, t -> {
            Map<Integer, TopicQueue> queues = new LinkedHashMap<>();
            for (int i = 0; i < queueCount; i++) {
                queues.put(i, new TopicQueue(i, maxMessagesPerQueue));
            }
            log.info("[MQ] topic auto-created: {} ({} queues)", t, queueCount);
            return queues;
        });
    }

    public int getQueueCount() {
        return queueCount;
    }

    public synchronized Map<String, Map<Integer, TopicQueue>> getTopics() {
        return new LinkedHashMap<>(topics);
    }

    public synchronized Map<Integer, TopicQueue> getTopic(String topic) {
        return topics.get(topic);
    }

    public synchronized boolean clearTopic(String topic) {
        Map<Integer, TopicQueue> queues = topics.get(topic);
        if (queues == null) {
            return false;
        }
        queues.values().forEach(TopicQueue::clear);
        return true;
    }

    /** The retained message at (topic, queueId, offset); null when unknown or evicted. */
    public synchronized MqMessage getMessage(String topic, int queueId, long offset) {
        Map<Integer, TopicQueue> queues = topics.get(topic);
        if (queues == null) {
            return null;
        }
        TopicQueue queue = queues.get(queueId);
        return queue == null ? null : queue.findByOffset(offset);
    }

    public synchronized int totalRetainedMessages() {
        int n = 0;
        for (Map<Integer, TopicQueue> queues : topics.values()) {
            for (TopicQueue q : queues.values()) {
                n += q.getRetainedCount();
            }
        }
        return n;
    }

    public synchronized long totalMaxOffsetSum() {
        long n = 0;
        for (Map<Integer, TopicQueue> queues : topics.values()) {
            for (TopicQueue q : queues.values()) {
                n += q.getMaxOffset();
            }
        }
        return n;
    }

    // ------------------------------------------------------------------ send

    public synchronized MqMessage send(String topic, int requestedQueueId, byte[] body,
                                       int flag, int sysFlag, Map<String, String> properties) {
        Map<Integer, TopicQueue> queues = getOrCreateTopic(topic);
        int queueId = requestedQueueId;
        if (queueId < 0 || queueId >= queueCount) {
            queueId = (int) (rrQueuePicker.getAndIncrement() % queueCount);
        }
        MqMessage msg = new MqMessage();
        msg.topic = topic;
        msg.body = body == null ? new byte[0] : body;
        msg.flag = flag;
        msg.sysFlag = sysFlag;
        msg.bornTimestamp = System.currentTimeMillis();
        msg.storeTimestamp = System.currentTimeMillis();
        if (properties != null) {
            msg.properties.putAll(properties);
        }
        msg.physicalOffset = physicalOffsetGen.incrementAndGet();
        TopicQueue queue = queues.get(queueId);
        queue.append(msg);
        byPhysicalOffset.put(msg.physicalOffset, msg);
        notifyAppend(topic, queueId);
        return msg;
    }

    /** msgId string: hex(storeHost 4B + port 4B + physicalOffset 8B) - 32 chars. */
    public String toMsgId(MqMessage msg) {
        ByteBuffer buf = ByteBuffer.allocate(16);
        buf.put(storeHostIp);
        buf.putInt(storeHostPort);
        buf.putLong(msg.physicalOffset);
        StringBuilder sb = new StringBuilder(32);
        for (byte b : buf.array()) {
            sb.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
        }
        return sb.toString();
    }

    public MqMessage findByPhysicalOffset(long offset) {
        return byPhysicalOffset.get(offset);
    }

    // ------------------------------------------------------------------ consumers / offsets

    public void registerHeartbeat(String clientId, String consumerGroup,
                                  Map<String, String> subscriptions) {
        if (consumerGroup != null && clientId != null) {
            consumerClients.computeIfAbsent(consumerGroup, g -> ConcurrentHashMap.newKeySet())
                    .add(clientId);
            if (subscriptions != null && !subscriptions.isEmpty()) {
                consumerSubscriptions.computeIfAbsent(consumerGroup, g -> new LinkedHashMap<>())
                        .putAll(subscriptions);
            }
        }
    }

    public void unregisterClient(String clientId, String consumerGroup) {
        if (clientId == null) {
            return;
        }
        if (consumerGroup != null) {
            Set<String> ids = consumerClients.get(consumerGroup);
            if (ids != null) {
                ids.remove(clientId);
            }
        } else {
            for (Set<String> ids : consumerClients.values()) {
                ids.remove(clientId);
            }
        }
    }

    /** Never empty: falls back to a synthetic id so the client rebalance can assign queues. */
    public synchronized List<String> getConsumerIds(String group) {
        Set<String> ids = consumerClients.get(group);
        List<String> list = ids == null ? new ArrayList<>() : new ArrayList<>(ids);
        if (list.isEmpty()) {
            list.add("127.0.0.1@" + group);
        }
        return list;
    }

    public void updateConsumerOffset(String group, String topic, int queueId, long commitOffset) {
        committedOffsets.computeIfAbsent(group, g -> new LinkedHashMap<>())
                .computeIfAbsent(topic, t -> new LinkedHashMap<>())
                .put(queueId, commitOffset);
    }

    /** Returns null when never committed (client falls back to consumeFromWhere). */
    public Long queryConsumerOffset(String group, String topic, int queueId) {
        Map<String, Map<Integer, Long>> g = committedOffsets.get(group);
        if (g == null) {
            return null;
        }
        Map<Integer, Long> t = g.get(topic);
        return t == null ? null : t.get(queueId);
    }

    public synchronized List<String> getConsumerGroups() {
        return new ArrayList<>(consumerClients.keySet());
    }

    public synchronized Set<String> getConsumerClientsOf(String group) {
        Set<String> ids = consumerClients.get(group);
        return ids == null ? new HashSet<>() : new HashSet<>(ids);
    }

    public synchronized Map<String, Map<Integer, Long>> getGroupOffsets(String group) {
        Map<String, Map<Integer, Long>> t = committedOffsets.get(group);
        return t == null ? new LinkedHashMap<>() : new LinkedHashMap<>(t);
    }

    public synchronized Map<String, String> getGroupSubscriptions(String group) {
        Map<String, String> s = consumerSubscriptions.get(group);
        return s == null ? new LinkedHashMap<>() : new LinkedHashMap<>(s);
    }

    // ------------------------------------------------------------------ wake long polls

    public void addAppendListener(Consumer<String> topicQueueListener) {
        appendListeners.add(topicQueueListener);
    }

    private void notifyAppend(String topic, int queueId) {
        String key = topic + "@" + queueId;
        for (Consumer<String> l : appendListeners) {
            l.accept(key);
        }
    }

    public String brokerAddress() {
        return "127.0.0.1:" + brokerPort;
    }

    public String getBrokerName() {
        return brokerName;
    }

    public int getBrokerPort() {
        return brokerPort;
    }

    /** Store host bytes for the PULL binary encoder. */
    public byte[] getStoreHostIp() {
        return storeHostIp.clone();
    }

    public int getStoreHostPort() {
        return storeHostPort;
    }

    public static Comparator<MqMessage> byQueueOffset() {
        return Comparator.comparingLong(m -> m.queueOffset);
    }

    public Collection<MqMessage> allMessagesOf(Map<Integer, TopicQueue> queues) {
        List<MqMessage> all = new ArrayList<>();
        for (TopicQueue q : queues.values()) {
            all.addAll(q.peekLatest(Integer.MAX_VALUE));
        }
        all.sort(byQueueOffset());
        return all;
    }
}
