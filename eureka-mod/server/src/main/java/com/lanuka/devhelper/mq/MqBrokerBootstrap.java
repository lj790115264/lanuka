package com.lanuka.devhelper.mq;

import com.lanuka.devhelper.config.DevHelperProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.atomic.AtomicReference;

import javax.annotation.PreDestroy;

/**
 * Lifecycle for the embedded RocketMQ-compatible in-memory broker:
 * starts the NameServer + Broker listeners after the app is ready, shuts them
 * down on context close, and exposes the live state to the admin API.
 */
@Component
public class MqBrokerBootstrap {

    private static final Logger log = LoggerFactory.getLogger(MqBrokerBootstrap.class);

    private final DevHelperProperties properties;

    /** Null when disabled or failed to start; the admin API reports this state. */
    private final AtomicReference<BrokerRuntime> runtime = new AtomicReference<>();

    public MqBrokerBootstrap(DevHelperProperties properties) {
        this.properties = properties;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void onReady() {
        DevHelperProperties.Mq cfg = properties.getMq();
        if (!cfg.isEnabled()) {
            log.info("[MQ] module disabled by config (devhelper.mq.enabled=false)");
            return;
        }
        try {
            InMemoryMqBroker broker = new InMemoryMqBroker(
                    cfg.getBrokerName(), cfg.getBrokerPort(), cfg.getMaxMessagesPerQueue(), cfg.getQueueCount());
            ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "mq-suspend-timer");
                t.setDaemon(true);
                return t;
            });
            NameServerHandler nsHandler = new NameServerHandler(broker);
            BrokerHandler brokerHandler = new BrokerHandler(broker, scheduler);

            RemotingServer nameserver = new RemotingServer("mq-nameserver", cfg.getNameserverPort(),
                    (ch, msg) -> nsHandler.dispatch(ch, msg));
            RemotingServer brokerServer = new RemotingServer("mq-broker", cfg.getBrokerPort(),
                    (ch, msg) -> brokerHandler.dispatch(ch, msg));
            nameserver.start();
            brokerServer.start();

            runtime.set(new BrokerRuntime(broker, nameserver, brokerServer, scheduler, cfg.getNameserverPort()));
            log.info("[MQ] DevHelper message queue ready - rocketmq nameserver: 127.0.0.1:{}, broker: 127.0.0.1:{}",
                    cfg.getNameserverPort(), cfg.getBrokerPort());
        } catch (Exception e) {
            log.error("[MQ] failed to start embedded broker on ports {}/{}: {} - module reported DOWN",
                    cfg.getNameserverPort(), cfg.getBrokerPort(), e.getMessage(), e);
        }
    }

    @PreDestroy
    public void shutdown() {
        BrokerRuntime r = runtime.getAndSet(null);
        if (r != null) {
            r.nameserver.stop();
            r.brokerServer.stop();
            r.scheduler.shutdownNow();
        }
    }

    public BrokerRuntime current() {
        return runtime.get();
    }

    public static class BrokerRuntime {
        public final InMemoryMqBroker broker;
        public final RemotingServer nameserver;
        public final RemotingServer brokerServer;
        public final ScheduledExecutorService scheduler;
        public final int nameserverPort;

        BrokerRuntime(InMemoryMqBroker broker, RemotingServer nameserver,
                      RemotingServer brokerServer, ScheduledExecutorService scheduler, int nameserverPort) {
            this.broker = broker;
            this.nameserver = nameserver;
            this.brokerServer = brokerServer;
            this.scheduler = scheduler;
            this.nameserverPort = nameserverPort;
        }
    }
}
