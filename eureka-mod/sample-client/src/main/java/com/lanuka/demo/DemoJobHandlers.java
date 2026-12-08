package com.lanuka.demo;

import com.xxl.job.core.context.XxlJobHelper;
import com.xxl.job.core.handler.annotation.XxlJob;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Demo handlers for the DevHelper JOB console:
 * - demoJobHandler: echoes the trigger params (happy path)
 * - demoSlowJobHandler: runs ~60s with periodic log lines (rolling log view + kill)
 * - demoFailJobHandler: reports failure (failure path)
 */
@Component
public class DemoJobHandlers {

    private static final Logger log = LoggerFactory.getLogger(DemoJobHandlers.class);

    @XxlJob("demoJobHandler")
    public void demoJobHandler() {
        String param = XxlJobHelper.getJobParam();
        XxlJobHelper.log("demoJobHandler start, param=[{}]", param);
        for (int i = 1; i <= 3; i++) {
            XxlJobHelper.log("step {} done", i);
        }
        XxlJobHelper.handleSuccess("demo done, param=" + param);
    }

    @XxlJob("demoSlowJobHandler")
    public void demoSlowJobHandler() throws InterruptedException {
        String param = XxlJobHelper.getJobParam();
        XxlJobHelper.log("demoSlowJobHandler start, will run ~60s, param=[{}]", param);
        for (int i = 1; i <= 30; i++) {
            Thread.sleep(2000);
            XxlJobHelper.log("tick {} / 30 (param={})", i, param);
            log.info("xxl demo slow job tick {}", i);
        }
        XxlJobHelper.handleSuccess("slow job finished");
    }

    @XxlJob("demoFailJobHandler")
    public void demoFailJobHandler() {
        String param = XxlJobHelper.getJobParam();
        XxlJobHelper.log("demoFailJobHandler start, param=[{}]", param);
        XxlJobHelper.handleFail("intentional failure for console testing");
    }
}
