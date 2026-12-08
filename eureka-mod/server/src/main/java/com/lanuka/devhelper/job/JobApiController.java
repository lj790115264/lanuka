package com.lanuka.devhelper.job;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.lanuka.devhelper.config.DevHelperProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import javax.servlet.http.HttpServletRequest;
import java.util.List;

/**
 * The xxl-job 2.3.0 admin-side /api surface executors call:
 * /api/registry (30s beat), /api/registryRemove (shutdown) and /api/callback
 * (batched result callbacks). Always HTTP 200 with a ReturnT JSON body,
 * token-checked via XXL-JOB-ACCESS-TOKEN only when a token is configured.
 *
 * /xxl-job-admin/api/* is served as an alias: official xxl-job-admin is
 * conventionally deployed under that context path, so company executors can
 * switch to DevHelper by only swapping the host:port in their
 * xxl.job.admin.addresses, keeping the /xxl-job-admin suffix.
 */
@RestController
@RequestMapping({"/api", "/xxl-job-admin/api"})
public class JobApiController {

    private static final Logger log = LoggerFactory.getLogger(JobApiController.class);

    private final DevHelperProperties props;
    private final JobRegistry registry;
    private final JobTriggerLog triggerLog;
    private final ObjectMapper mapper;

    public JobApiController(DevHelperProperties props, JobRegistry registry,
                            JobTriggerLog triggerLog, ObjectMapper mapper) {
        this.props = props;
        this.registry = registry;
        this.triggerLog = triggerLog;
        this.mapper = mapper;
    }

    @PostMapping("/{uri}")
    public XxlReturn<Void> handle(@PathVariable("uri") String uri,
                                  @RequestBody(required = false) String body,
                                  HttpServletRequest request) {
        String token = props.getJob().getAccessToken();
        if (token != null && token.trim().length() > 0
                && !token.equals(request.getHeader(JobRemotingUtil.ACCESS_TOKEN_HEADER))) {
            return XxlReturn.fail("The access token is wrong.");
        }
        if (!props.getJob().isEnabled()) {
            return XxlReturn.fail("job module disabled");
        }
        try {
            switch (uri) {
                case "registry": {
                    RegistryParam param = mapper.readValue(orEmpty(body), RegistryParam.class);
                    if (isBlank(param.getRegistryGroup()) || isBlank(param.getRegistryKey())
                            || isBlank(param.getRegistryValue())) {
                        return XxlReturn.fail("registryGroup, registryKey, registryValue are required");
                    }
                    // Official helper only processes EXECUTOR beats for grouping.
                    if ("EXECUTOR".equals(param.getRegistryGroup())) {
                        registry.register(param.getRegistryKey(), param.getRegistryValue());
                    }
                    return XxlReturn.success();
                }
                case "registryRemove": {
                    RegistryParam param = mapper.readValue(orEmpty(body), RegistryParam.class);
                    if (isBlank(param.getRegistryKey()) || isBlank(param.getRegistryValue())) {
                        return XxlReturn.fail("registryKey, registryValue are required");
                    }
                    registry.remove(param.getRegistryKey(), param.getRegistryValue());
                    return XxlReturn.success();
                }
                case "callback": {
                    List<CallbackParam> list =
                            mapper.readValue(orEmpty(body), mapper.getTypeFactory().constructCollectionType(List.class, CallbackParam.class));
                    if (list == null || list.isEmpty()) {
                        return XxlReturn.fail("callback param list is empty");
                    }
                    for (CallbackParam p : list) {
                        if (p.getLogId() <= 0) {
                            continue;
                        }
                        triggerLog.applyCallback(p.getLogId(), p.getHandleCode(), p.getHandleMsg());
                        log.info("[JOB] callback logId={} handleCode={} msg={}",
                                p.getLogId(), p.getHandleCode(), p.getHandleMsg());
                    }
                    return XxlReturn.success();
                }
                default:
                    return XxlReturn.fail("invalid request, uri-mapping(/" + uri + ") not found.");
            }
        } catch (Exception e) {
            log.warn("[JOB] bad /api/{} request: {}", uri, e.getMessage());
            return XxlReturn.fail("invalid request body: " + e.getMessage());
        }
    }

    private static String orEmpty(String body) {
        return body == null ? "" : body;
    }

    private static boolean isBlank(String s) {
        return s == null || s.trim().isEmpty();
    }
}
