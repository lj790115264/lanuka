package com.lanuka.devhelper.job;

import com.lanuka.devhelper.config.DevHelperProperties;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Admin API for the job module: executor list, manual trigger with params,
 * trigger history, result callbacks and rolling log proxy. Error conventions
 * mirror MqAdminController ({error} bodies with 400/404/502/503).
 *
 * Trigger modes: BEAN / GLUE_GROOVY via a live executor, or local=true to run
 * a Groovy script in-process (LocalGroovyRunner) - records keep address="local"
 * so kill/log-detail route to the local runner and log store instead of the
 * executor proxy.
 */
@RestController
@RequestMapping("/admin/api/job")
public class JobAdminController {

    /** Body cap for GLUE script sources. */
    private static final int MAX_GLUE_SOURCE_BYTES = 128 * 1024;

    private final DevHelperProperties props;
    private final JobRegistry registry;
    private final JobTriggerLog triggerLog;
    private final JobTriggerService triggerService;
    private final LocalGroovyRunner localRunner;
    private final LocalJobLogStore localLogStore;

    public JobAdminController(DevHelperProperties props, JobRegistry registry,
                              JobTriggerLog triggerLog, JobTriggerService triggerService,
                              LocalGroovyRunner localRunner, LocalJobLogStore localLogStore) {
        this.props = props;
        this.registry = registry;
        this.triggerLog = triggerLog;
        this.triggerService = triggerService;
        this.localRunner = localRunner;
        this.localLogStore = localLogStore;
    }

    @GetMapping("/status")
    public Map<String, Object> status() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("enabled", props.getJob().isEnabled());
        result.put("appCount", registry.appCount());
        result.put("addressCount", registry.addressCount());
        result.putAll(triggerLog.todayStats());
        return result;
    }

    @GetMapping("/apps")
    public Object apps() {
        if (!props.getJob().isEnabled()) {
            return notStarted();
        }
        return registry.appsSnapshot();
    }

    @PostMapping("/trigger")
    public Object trigger(@RequestBody Map<String, Object> body) {
        if (!props.getJob().isEnabled()) {
            return notStarted();
        }
        boolean local = boolOf(body.get("local"));
        String glueType = str(body.get("glueType"));
        if (glueType == null || glueType.trim().isEmpty()) {
            glueType = JobTriggerService.GLUE_BEAN;
        } else if (!JobTriggerService.isValidGlueType(glueType.trim())) {
            return badRequest("unknown glueType: " + glueType + " (BEAN / GLUE_GROOVY)");
        }
        glueType = glueType.trim();
        String glueSource = str(body.get("glueSource"));
        if (glueType.equals(JobTriggerService.GLUE_GROOVY)) {
            if (glueSource == null || glueSource.trim().isEmpty()) {
                return badRequest("glueSource is required for GLUE_GROOVY");
            }
            if (glueSource.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > MAX_GLUE_SOURCE_BYTES) {
                return badRequest("glueSource exceeds " + MAX_GLUE_SOURCE_BYTES + " bytes");
            }
        } else if (glueSource == null) {
            glueSource = "";
        }

        String blockStrategy = str(body.get("blockStrategy"));
        if (blockStrategy == null || blockStrategy.trim().isEmpty()) {
            blockStrategy = JobTriggerService.BLOCK_SERIAL;
        } else if (!JobTriggerService.isValidBlockStrategy(blockStrategy)) {
            return badRequest("unknown blockStrategy: " + blockStrategy
                    + " (SERIAL_EXECUTION / DISCARD_LATER / COVER_EARLY)");
        }
        int timeout = intOf(body.get("timeoutSeconds"), 0);
        if (timeout < 0) {
            return badRequest("timeoutSeconds must be >= 0 (0 = no limit)");
        }
        String params = str(body.get("executorParams"));

        // Local mode: run the Groovy script in this process; no executor needed.
        if (local) {
            if (!glueType.equals(JobTriggerService.GLUE_GROOVY)) {
                return badRequest("local=true only supports glueType GLUE_GROOVY");
            }
            return toJson(localRunner.submit(glueSource, params, timeout));
        }

        String appname = str(body.get("appname"));
        String address = str(body.get("address"));
        String handler = str(body.get("executorHandler"));
        if (appname == null || appname.trim().isEmpty()) {
            return badRequest("appname is required");
        }
        // GLUE_GROOVY runs via the executor's ScriptJobHandler; no bean handler name needed.
        if (handler == null || handler.trim().isEmpty()) {
            if (glueType.equals(JobTriggerService.GLUE_BEAN)) {
                return badRequest("executorHandler is required");
            }
            handler = "";
        }
        String resolved = triggerService.resolveAddress(appname.trim(), address);
        if (resolved == null) {
            return badRequest("no alive executor address for app: " + appname.trim()
                    + " (executor must be connected and beating)");
        }
        JobTriggerLog.Record rec = triggerService.trigger(appname.trim(), resolved, handler.trim(),
                params, blockStrategy, timeout, glueType, glueSource);
        return toJson(rec);
    }

    @GetMapping("/logs")
    public Object logs(@RequestParam(defaultValue = "200") int limit) {
        if (!props.getJob().isEnabled()) {
            return notStarted();
        }
        List<JobTriggerLog.Record> all = triggerLog.latest();
        int n = Math.min(Math.max(limit, 1), all.size());
        List<Map<String, Object>> list = new java.util.ArrayList<>();
        for (JobTriggerLog.Record r : all.subList(0, n)) {
            list.add(toJson(r));
        }
        return list;
    }

    @PostMapping("/logs/{logId}/kill")
    public Object kill(@PathVariable long logId) {
        if (!props.getJob().isEnabled()) {
            return notStarted();
        }
        JobTriggerLog.Record rec = triggerLog.find(logId);
        if (rec == null) {
            return notFound("trigger log not found: " + logId);
        }
        // Local runs never touch the executor proxy.
        if (LocalGroovyRunner.LOCAL_ADDRESS.equals(rec.address)) {
            boolean killed = localRunner.kill(logId);
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("logId", logId);
            result.put("killed", killed);
            result.put("msg", killed ? "stop flag raised, interrupt sent" : "not running anymore");
            return result;
        }
        try {
            XxlReturn<Object> ret = triggerService.kill(rec);
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("logId", logId);
            result.put("killed", ret.getCode() == XxlReturn.SUCCESS_CODE);
            result.put("msg", ret.getMsg());
            return result;
        } catch (IOException e) {
            return badGateway("call executor failed: " + e.getMessage());
        }
    }

    @GetMapping("/logs/{logId}/log-detail")
    public Object logDetail(@PathVariable long logId,
                            @RequestParam(defaultValue = "1") int fromLineNum) {
        if (!props.getJob().isEnabled()) {
            return notStarted();
        }
        JobTriggerLog.Record rec = triggerLog.find(logId);
        if (rec == null) {
            return notFound("trigger log not found: " + logId);
        }
        // Local runs read from the in-memory log store, not the executor proxy.
        if (LocalGroovyRunner.LOCAL_ADDRESS.equals(rec.address)) {
            return localLogStore.read(logId, Math.max(fromLineNum, 1), rec);
        }
        try {
            return triggerService.readLog(rec, Math.max(fromLineNum, 1));
        } catch (IOException e) {
            return badGateway("call executor failed: " + e.getMessage());
        }
    }

    // ------------------------------------------------------------ helpers

    private static Map<String, Object> toJson(JobTriggerLog.Record r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("logId", r.logId);
        m.put("appname", r.appname);
        m.put("address", r.address);
        m.put("executorHandler", r.executorHandler);
        m.put("executorParams", r.executorParams);
        m.put("blockStrategy", r.blockStrategy);
        m.put("executorTimeout", r.executorTimeout);
        m.put("glueType", r.glueType);
        m.put("triggerTime", r.triggerTime);
        m.put("triggerCode", r.triggerCode);
        m.put("triggerMsg", r.triggerMsg);
        m.put("handleTime", r.handleTime);
        m.put("handleCode", r.handleCode);
        m.put("handleMsg", r.handleMsg);
        m.put("status", statusOf(r));
        return m;
    }

    private static String statusOf(JobTriggerLog.Record r) {
        if (r.triggerCode != XxlReturn.SUCCESS_CODE) {
            return "trigger-failed";
        }
        if (r.handleCode == 0) {
            return "running";
        }
        return r.handleCode == XxlReturn.SUCCESS_CODE ? "success" : "failed";
    }

    private static String str(Object o) {
        return o == null ? null : String.valueOf(o);
    }

    private static boolean boolOf(Object o) {
        if (o instanceof Boolean) {
            return (Boolean) o;
        }
        return o != null && ("true".equalsIgnoreCase(String.valueOf(o).trim()));
    }

    private static int intOf(Object o, int dft) {
        if (o instanceof Number) {
            return ((Number) o).intValue();
        }
        try {
            return o == null ? dft : Integer.parseInt(String.valueOf(o).trim());
        } catch (NumberFormatException e) {
            return dft;
        }
    }

    private ResponseEntity<Object> notStarted() {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(errorBody("JOB module disabled (devhelper.job.enabled=false)"));
    }

    private ResponseEntity<Object> badRequest(String message) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(errorBody(message));
    }

    private ResponseEntity<Object> notFound(String message) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(errorBody(message));
    }

    private ResponseEntity<Object> badGateway(String message) {
        return ResponseEntity.status(HttpStatus.BAD_GATEWAY).body(errorBody(message));
    }

    private static Map<String, Object> errorBody(String message) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("error", message);
        return m;
    }
}
