package com.lanuka.devhelper.es;

import com.lanuka.devhelper.config.DevHelperProperties;
import com.lanuka.devhelper.es.http.EsHttpHandler;
import com.lanuka.devhelper.es.http.EsHttpServer;
import com.lanuka.devhelper.es.http.ScrollRegistry;
import com.lanuka.devhelper.es.query.SearchService;
import com.lanuka.devhelper.es.store.EsStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import javax.annotation.PreDestroy;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Lifecycle for the embedded Elasticsearch-5.6-compatible server: starts the
 * HTTP listener after the app is ready, shuts it down on context close, and
 * exposes the live state to the admin API (same pattern as MqBrokerBootstrap).
 */
@Component
public class EsServerBootstrap {

    private static final Logger log = LoggerFactory.getLogger(EsServerBootstrap.class);

    private final DevHelperProperties properties;
    private final EsStore store;
    private final SearchService searchService;

    /** Null when disabled or failed to start; the admin API reports this state. */
    private final AtomicReference<EsRuntime> runtime = new AtomicReference<>();

    public EsServerBootstrap(DevHelperProperties properties, EsStore store, SearchService searchService) {
        this.properties = properties;
        this.store = store;
        this.searchService = searchService;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void onReady() {
        DevHelperProperties.Es cfg = properties.getEs();
        if (!cfg.isEnabled()) {
            log.info("[ES] module disabled by config (devhelper.es.enabled=false)");
            return;
        }
        try {
            EsHttpHandler handler = new EsHttpHandler(store, searchService,
                    new ScrollRegistry(cfg.getMaxScrollContexts()), cfg);
            EsHttpServer server = new EsHttpServer("es-http", cfg.getHttpPort(), handler);
            server.start();
            runtime.set(new EsRuntime(server, cfg.getHttpPort()));
            log.info("[ES] DevHelper Elasticsearch ready - point elasticsearch-rest-high-level-client 5.6.x at http://127.0.0.1:{}",
                    cfg.getHttpPort());
        } catch (Exception e) {
            log.error("[ES] failed to start embedded server on port {}: {} - module reported DOWN",
                    cfg.getHttpPort(), e.getMessage(), e);
        }
    }

    @PreDestroy
    public void shutdown() {
        EsRuntime r = runtime.getAndSet(null);
        if (r != null) {
            r.server.stop();
        }
    }

    public EsRuntime current() {
        return runtime.get();
    }

    public static class EsRuntime {
        public final EsHttpServer server;
        public final int httpPort;

        EsRuntime(EsHttpServer server, int httpPort) {
            this.server = server;
            this.httpPort = httpPort;
        }
    }
}
