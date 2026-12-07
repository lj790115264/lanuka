package com.lanuka.devhelper.mq;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

/**
 * A single queue of one topic: bounded ring of retained messages plus the
 * logical offset bookkeeping the RocketMQ client expects (min/max/next offsets).
 */
public class TopicQueue {

    private final int queueId;
    private final int capacity;
    private final ArrayDeque<MqMessage> retained = new ArrayDeque<>();
    /** Offset the NEXT appended message gets (always monotonic). */
    private long maxOffset = 0;
    /** Offset of the oldest retained message (advances when the ring evicts). */
    private long minOffset = 0;

    public TopicQueue(int queueId, int capacity) {
        this.queueId = queueId;
        this.capacity = capacity;
    }

    public synchronized long append(MqMessage msg) {
        msg.queueId = queueId;
        msg.queueOffset = maxOffset++;
        retained.addLast(msg);
        while (retained.size() > capacity) {
            retained.removeFirst();
            minOffset++;
        }
        return msg.queueOffset;
    }

    /**
     * Messages from the given logical offset (clamped to the retained range),
     * at most {@code maxNums}, filtered by tag expression ("*" or "A||B").
     */
    public synchronized List<MqMessage> slice(long fromOffset, int maxNums, String tagExpression) {
        List<String> tags = parseTagSet(tagExpression);
        boolean matchAll = tags == null;
        List<MqMessage> result = new ArrayList<>();
        if (fromOffset < minOffset) {
            fromOffset = minOffset;
        }
        // retained deque starts at minOffset
        long skip = fromOffset - minOffset;
        if (skip < 0) {
            skip = 0;
        }
        int i = 0;
        for (MqMessage m : retained) {
            long thisOffset = minOffset + i++;
            if (thisOffset < fromOffset) {
                continue;
            }
            if (result.size() >= maxNums) {
                break;
            }
            if (matchAll || (m.getTag() != null && tags.contains(m.getTag()))) {
                result.add(m);
            }
        }
        return result;
    }

    /** tagExpression "*" or null/empty → match all (null); "A||B" → set (empty string entries dropped). */
    private static List<String> parseTagSet(String expression) {
        if (expression == null || expression.isEmpty() || "*".equals(expression.trim())) {
            return null;
        }
        List<String> tags = new ArrayList<>();
        for (String t : expression.split("\\|\\|")) {
            if (!t.trim().isEmpty()) {
                tags.add(t.trim());
            }
        }
        return tags;
    }

    public synchronized int getQueueId() {
        return queueId;
    }

    public synchronized long getMaxOffset() {
        return maxOffset;
    }

    public synchronized long getMinOffset() {
        return minOffset;
    }

    public synchronized int getRetainedCount() {
        return retained.size();
    }

    public synchronized List<MqMessage> peekLatest(int limit) {
        List<MqMessage> all = new ArrayList<>(retained);
        int from = Math.max(0, all.size() - limit);
        return new ArrayList<>(all.subList(from, all.size()));
    }

    /** The retained message at an exact logical offset, or null (never stored / evicted). */
    public synchronized MqMessage findByOffset(long offset) {
        if (offset < minOffset || offset >= maxOffset) {
            return null;
        }
        long skip = offset - minOffset;
        int i = 0;
        for (MqMessage m : retained) {
            if (i++ == skip) {
                return m;
            }
        }
        return null;
    }

    public synchronized void clear() {
        retained.clear();
        minOffset = maxOffset;
    }
}
