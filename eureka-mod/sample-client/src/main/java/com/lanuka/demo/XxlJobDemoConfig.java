package com.lanuka.demo;

import com.xxl.job.core.executor.impl.XxlJobSpringExecutor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * DevHelper JOB module end-to-end verification: a REAL vanilla xxl-job-core
 * 2.3.0 executor registering with the embedded DevHelper scheduler via the
 * official /api/registry protocol. All settings overridable with xxl.job.*.
 */
@Configuration
public class XxlJobDemoConfig {

    @Value("${xxl.job.admin.addresses:http://localhost:8761}")
    private String adminAddresses;

    @Value("${xxl.job.executor.appname:devhelper-demo}")
    private String appname;

    @Value("${xxl.job.executor.port:9999}")
    private int port;

    @Value("${xxl.job.accessToken:}")
    private String accessToken;

    @Value("${xxl.job.executor.logpath:./logs/xxl-job}")
    private String logPath;

    @Bean
    public XxlJobSpringExecutor xxlJobExecutor() {
        XxlJobSpringExecutor executor = new XxlJobSpringExecutor();
        executor.setAdminAddresses(adminAddresses);
        executor.setAppname(appname);
        executor.setPort(port);
        executor.setAccessToken(accessToken);
        executor.setLogPath(logPath);
        executor.setLogRetentionDays(7);
        return executor;
    }
}
