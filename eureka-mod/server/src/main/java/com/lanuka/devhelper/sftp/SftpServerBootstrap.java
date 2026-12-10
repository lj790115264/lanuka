package com.lanuka.devhelper.sftp;

import com.lanuka.devhelper.config.DevHelperProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Lifecycle for the embedded SFTP server: starts the listener after the app
 * is ready when the module is enabled (devhelper.sftp.enabled). Failures are
 * captured by the service and surfaced through the admin status endpoint.
 */
@Component
public class SftpServerBootstrap {

    private static final Logger log = LoggerFactory.getLogger(SftpServerBootstrap.class);

    private final DevHelperProperties properties;
    private final SftpServerService service;

    public SftpServerBootstrap(DevHelperProperties properties, SftpServerService service) {
        this.properties = properties;
        this.service = service;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void onReady() {
        if (!properties.getSftp().isEnabled()) {
            log.info("[SFTP] module disabled by config (devhelper.sftp.enabled=false)");
            return;
        }
        String error = service.start();
        if (error == null) {
            log.info("[SFTP] DevHelper SFTP server module ready");
        } else {
            log.error("[SFTP] module reported DOWN: {}", error);
        }
    }
}
