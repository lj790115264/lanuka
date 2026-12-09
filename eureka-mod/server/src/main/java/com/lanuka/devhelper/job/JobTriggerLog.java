package com.lanuka.devhelper.job;

import com.lanuka.devhelper.config.DevHelperProperties;
import org.springframework.stereotype.Component;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * In-memory manual-trigger history. logId doubles as the protocol jobId so each
 * manual trigger gets a fresh executor JobThread (official executors retire idle
 * threads after ~90s, so unique-per-trigger jobIds never leak threads).
 */
@Component
public class JobTriggerLog {

    private final DevHelperProperties props;
    private final AtomicLong idGen = new AtomicLong();
    private final Deque<Record> records = new ArrayDeque<>();

    public JobTriggerLog(DevHelperProperties props) {
        this.props = props;
    }

    public static class Record {
        public long logId;
        public String appname;
        public String address;
        public String executorHandler;
        public String executorParams;
        public String blockStrategy;
        public int executorTimeout;
        public long triggerTime;
        /** "BEAN" for plain handlers, "GLUE_GROOVY" for script triggers. */
        public String glueType = JobTriggerService.GLUE_BEAN;
        /** Script source for GLUE triggers; empty for BEAN (not shown in list views). */
        public String glueSource = "";
        /** 0 until the /run round-trip completes; 200 = accepted by executor. */
        public volatile int triggerCode;
        public volatile String triggerMsg = "";
        public volatile long handleTime;
        /** 0 = callback not received yet; 200 = handler reported success. */
        public volatile int handleCode;
        public volatile String handleMsg;
    }

    public synchronized Record begin(String appname, String address, String executorHandler,
                                     String executorParams, String blockStrategy, int executorTimeout) {
        return begin(appname, address, executorHandler, executorParams, blockStrategy,
                executorTimeout, JobTriggerService.GLUE_BEAN, "");
    }

    public synchronized Record begin(String appname, String address, String executorHandler,
                                     String executorParams, String blockStrategy, int executorTimeout,
                                     String glueType, String glueSource) {
        Record r = new Record();
        r.logId = idGen.incrementAndGet();
        r.appname = appname;
        r.address = address;
        r.executorHandler = executorHandler;
        r.executorParams = executorParams;
        r.blockStrategy = blockStrategy;
        r.executorTimeout = executorTimeout;
        r.glueType = glueType == null || glueType.isEmpty() ? JobTriggerService.GLUE_BEAN : glueType;
        r.glueSource = glueSource == null ? "" : glueSource;
        r.triggerTime = System.currentTimeMillis();
        records.addFirst(r);
        while (records.size() > props.getJob().getMaxLogEntries()) {
            records.removeLast();
        }
        return r;
    }

    public void markTriggered(Record r, int code, String msg) {
        r.triggerCode = code;
        r.triggerMsg = msg == null ? "" : msg;
    }

    /** Callback from the executor; matched by logId, ignored when the record was evicted. */
    public synchronized void applyCallback(long logId, int handleCode, String handleMsg) {
        for (Record r : records) {
            if (r.logId == logId) {
                r.handleTime = System.currentTimeMillis();
                r.handleCode = handleCode;
                r.handleMsg = handleMsg == null ? "" : handleMsg;
                return;
            }
        }
    }

    public synchronized Record find(long logId) {
        for (Record r : records) {
            if (r.logId == logId) {
                return r;
            }
        }
        return null;
    }

    /** Newest-first view. */
    public synchronized List<Record> latest() {
        return new ArrayList<>(records);
    }

    /** Counters since local midnight, for the console stat cards. */
    public synchronized Map<String, Long> todayStats() {
        java.time.LocalDate today = java.time.LocalDate.now();
        long dayStart = today.atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli();
        long triggers = 0;
        long success = 0;
        long failed = 0;
        for (Record r : records) {
            if (r.triggerTime < dayStart) {
                continue;
            }
            triggers++;
            if (r.triggerCode == XxlReturn.SUCCESS_CODE && r.handleCode == XxlReturn.SUCCESS_CODE) {
                success++;
            } else if (r.triggerCode != XxlReturn.SUCCESS_CODE
                    || (r.handleCode != 0 && r.handleCode != XxlReturn.SUCCESS_CODE)) {
                failed++;
            }
        }
        Map<String, Long> stats = new java.util.LinkedHashMap<>();
        stats.put("todayTriggers", triggers);
        stats.put("todaySuccess", success);
        stats.put("todayFailed", failed);
        return stats;
    }
}
