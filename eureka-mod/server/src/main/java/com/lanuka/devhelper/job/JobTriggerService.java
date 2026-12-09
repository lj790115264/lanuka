package com.lanuka.devhelper.job;

import com.lanuka.devhelper.cli.GlueCliInjector;
import com.lanuka.devhelper.config.DevHelperProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Manual trigger core: resolves a target executor address, builds the full
 * 12-field TriggerParam of xxl-job 2.3.0 and proxies /run, /kill, /log calls.
 */
@Component
public class JobTriggerService {

    private static final Logger log = LoggerFactory.getLogger(JobTriggerService.class);

    /** Official ExecutorBlockStrategyEnum values. */
    public static final String BLOCK_SERIAL = "SERIAL_EXECUTION";
    public static final String BLOCK_DISCARD = "DISCARD_LATER";
    public static final String BLOCK_COVER = "COVER_EARLY";

    /** Official GlueTypeEnum values dispatchable here (BEAN handlers / Groovy scripts). */
    public static final String GLUE_BEAN = "BEAN";
    public static final String GLUE_GROOVY = "GLUE_GROOVY";

    private final DevHelperProperties props;
    private final JobRegistry registry;
    private final JobTriggerLog triggerLog;
    /** Global round-robin cursor for "auto" address picking. */
    private final AtomicLong rrCursor = new AtomicLong();

    public JobTriggerService(DevHelperProperties props, JobRegistry registry, JobTriggerLog triggerLog) {
        this.props = props;
        this.registry = registry;
        this.triggerLog = triggerLog;
    }

    public static boolean isValidBlockStrategy(String s) {
        return BLOCK_SERIAL.equals(s) || BLOCK_DISCARD.equals(s) || BLOCK_COVER.equals(s);
    }

    public static boolean isValidGlueType(String s) {
        return GLUE_BEAN.equals(s) || GLUE_GROOVY.equals(s);
    }

    /**
     * Resolve the trigger target: an explicitly chosen address wins (useful before
     * the first beat arrives), otherwise round-robin over the app's alive addresses.
     * Returns null when auto-pick finds none.
     */
    public String resolveAddress(String appname, String address) {
        if (address != null && !address.trim().isEmpty()) {
            return JobRemotingUtil.normalizeAddress(address);
        }
        List<String> alive = registry.aliveAddresses(appname);
        if (alive.isEmpty()) {
            return null;
        }
        int idx = (int) (Math.floorMod(rrCursor.getAndIncrement(), alive.size()));
        return alive.get(idx);
    }

    /**
     * Fire one manual trigger. Never throws: transport failures are recorded in
     * the trigger record (triggerCode=500) because that IS the visible result.
     */
    public JobTriggerLog.Record trigger(String appname, String address, String executorHandler,
                                        String executorParams, String blockStrategy, int executorTimeout) {
        return trigger(appname, address, executorHandler, executorParams, blockStrategy,
                executorTimeout, GLUE_BEAN, "");
    }

    /**
     * Fire one manual trigger with glue fields. For GLUE_GROOVY the script source
     * travels in TriggerParam; glueUpdatetime = triggerTime guarantees the executor
     * recompiles (its ScriptJobHandler cache keys on jobId+glueUpdatetime, and
     * jobId=logId is fresh per trigger anyway). Remote GLUE sources get the DevCli
     * helper appended at dispatch time (the record keeps the user's original text).
     */
    public JobTriggerLog.Record trigger(String appname, String address, String executorHandler,
                                        String executorParams, String blockStrategy, int executorTimeout,
                                        String glueType, String glueSource) {
        JobTriggerLog.Record rec = triggerLog.begin(appname, address, executorHandler,
                executorParams == null ? "" : executorParams, blockStrategy, executorTimeout,
                glueType, glueSource);
        try {
            String dispatchSource = rec.glueSource;
            if (GLUE_GROOVY.equals(rec.glueType)) {
                dispatchSource = GlueCliInjector.inject(props, rec.glueSource);
            }
            Map<String, Object> param = new LinkedHashMap<>();
            // All 12 official TriggerParam fields; jobId=logId keeps triggers independent.
            param.put("jobId", (int) rec.logId);
            param.put("executorHandler", rec.executorHandler);
            param.put("executorParams", rec.executorParams);
            param.put("executorBlockStrategy", rec.blockStrategy);
            param.put("executorTimeout", rec.executorTimeout);
            param.put("logId", rec.logId);
            param.put("logDateTime", rec.triggerTime);
            param.put("glueType", rec.glueType);
            param.put("glueSource", dispatchSource);
            param.put("glueUpdatetime", GLUE_GROOVY.equals(rec.glueType) ? rec.triggerTime : 0L);
            param.put("broadcastIndex", 0);
            param.put("broadcastTotal", 1);

            XxlReturn<Object> ret = JobRemotingUtil.postJson(rec.address, "run", token(), param,
                    props.getJob().getHttpTimeoutMs());
            String msg = ret.isSuccess() ? null
                    : (ret.getMsg() == null ? "executor returned code " + ret.getCode() : ret.getMsg());
            triggerLog.markTriggered(rec, ret.getCode(), msg);
            log.info("[JOB] trigger logId={} app={} handler={} addr={} -> code={} msg={}",
                    rec.logId, appname, executorHandler, rec.address, ret.getCode(), ret.getMsg());
        } catch (IOException e) {
            triggerLog.markTriggered(rec, XxlReturn.FAIL_CODE, "call executor failed: " + e.getMessage());
            log.warn("[JOB] trigger logId={} to {} failed: {}", rec.logId, rec.address, e.getMessage());
        }
        return rec;
    }

    /** Proxy /kill to the executor that owns this trigger. */
    public XxlReturn<Object> kill(JobTriggerLog.Record rec) throws IOException {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("jobId", (int) rec.logId);
        return JobRemotingUtil.postJson(rec.address, "kill", token(), body, props.getJob().getHttpTimeoutMs());
    }

    /**
     * Proxy /log (rolling log read). Mirrors the official admin's end-detection:
     * when the executor returns no new lines (fromLineNum > toLineNum) the view is
     * finished once a callback with a handle code arrived.
     */
    public Map<String, Object> readLog(JobTriggerLog.Record rec, int fromLineNum) throws IOException {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("logDateTim", rec.triggerTime);
        body.put("logId", rec.logId);
        body.put("fromLineNum", fromLineNum);
        XxlReturn<Object> ret = JobRemotingUtil.postJson(rec.address, "log", token(), body,
                props.getJob().getHttpTimeoutMs());

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("logId", rec.logId);
        result.put("fromLineNum", fromLineNum);
        result.put("toLineNum", 0);
        result.put("logContent", "");
        result.put("isEnd", false);
        Object content = ret.getContent();
        if (ret.isSuccess() && content instanceof Map) {
            Map<?, ?> c = (Map<?, ?>) content;
            result.put("fromLineNum", intOf(c.get("fromLineNum"), fromLineNum));
            result.put("toLineNum", intOf(c.get("toLineNum"), 0));
            Object text = c.get("logContent");
            result.put("logContent", text == null ? "" : String.valueOf(text));
            result.put("isEnd", Boolean.TRUE.equals(c.get("isEnd")));
        } else if (!ret.isSuccess()) {
            result.put("logContent", ret.getMsg() == null ? "executor returned code " + ret.getCode() : ret.getMsg());
        }
        int toLine = (int) result.get("toLineNum");
        boolean ended = fromLineNum > toLine && rec.handleCode > 0;
        result.put("ended", ended);
        result.put("handleCode", rec.handleCode);
        result.put("handleMsg", rec.handleMsg);
        return result;
    }

    private String token() {
        return props.getJob().getAccessToken();
    }

    private static int intOf(Object o, int dft) {
        if (o instanceof Number) {
            return ((Number) o).intValue();
        }
        try {
            return o == null ? dft : Integer.parseInt(String.valueOf(o));
        } catch (NumberFormatException e) {
            return dft;
        }
    }
}
