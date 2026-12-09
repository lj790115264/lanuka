package com.lanuka.devhelper.job;

import org.springframework.stereotype.Component;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Rolling log buffer for locally-executed Groovy jobs, mirroring the executor
 * /log reply shape that JobTriggerService.readLog() produces so the console's
 * log dialog needs no special-casing beyond the address=="local" branch.
 */
@Component
public class LocalJobLogStore {

    /** Lines kept per job (drop-oldest, like executor file rotation). */
    static final int MAX_LINES = 1000;

    private final ConcurrentHashMap<Long, LogBuffer> logs = new ConcurrentHashMap<>();

    public void open(long logId) {
        logs.put(logId, new LogBuffer());
    }

    public void append(long logId, String line) {
        LogBuffer buf = logs.get(logId);
        if (buf != null) {
            buf.append(line);
        }
    }

    /** Seals the buffer: further appends are ignored and the view can reach isEnd. */
    public void end(long logId) {
        LogBuffer buf = logs.get(logId);
        if (buf != null) {
            buf.ended = true;
        }
    }

    /**
     * Rolling-log view with the same fields as the executor /log proxy reply:
     * logId, fromLineNum, toLineNum, logContent, isEnd, ended, handleCode, handleMsg.
     */
    public Map<String, Object> read(long logId, int fromLineNum, JobTriggerLog.Record rec) {
        LogBuffer buf = logs.get(logId);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("logId", logId);
        result.put("fromLineNum", fromLineNum);
        result.put("toLineNum", 0);
        result.put("logContent", "");
        result.put("isEnd", false);
        if (buf == null) {
            // Evicted or unknown: report whatever the callback recorded.
            result.put("isEnd", rec.handleCode > 0);
        } else {
            String content = buf.read(fromLineNum);
            int toLine = buf.totalLines;
            result.put("toLineNum", toLine);
            result.put("logContent", content);
            // Same end-detection as the official rolling log: no new lines beyond
            // fromLineNum once the handle callback arrived.
            result.put("isEnd", buf.ended && fromLineNum > toLine && rec.handleCode > 0);
        }
        result.put("ended", rec.handleCode > 0);
        result.put("handleCode", rec.handleCode);
        result.put("handleMsg", rec.handleMsg);
        return result;
    }

    static class LogBuffer {
        private final Deque<String> lines = new ArrayDeque<>();
        private int totalLines;
        private volatile boolean ended;

        synchronized void append(String line) {
            if (ended || line == null) {
                return;
            }
            if (lines.size() >= MAX_LINES) {
                lines.removeFirst();
            }
            lines.addLast(line);
            totalLines++;
        }

        synchronized String read(int fromLineNum) {
            int skip = Math.max(fromLineNum - 1, 0);
            StringBuilder sb = new StringBuilder();
            int index = 1;
            for (String line : lines) {
                if (index > skip) {
                    if (sb.length() > 0) {
                        sb.append('\n');
                    }
                    sb.append(line);
                }
                index++;
            }
            return sb.toString();
        }
    }
}
