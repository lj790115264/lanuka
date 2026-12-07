package com.lanuka.demo;

import org.apache.rocketmq.client.consumer.DefaultMQPushConsumer;
import org.apache.rocketmq.client.consumer.listener.ConsumeConcurrentlyContext;
import org.apache.rocketmq.client.consumer.listener.ConsumeConcurrentlyStatus;
import org.apache.rocketmq.client.consumer.listener.MessageListenerConcurrently;
import org.apache.rocketmq.client.producer.DefaultMQProducer;
import org.apache.rocketmq.client.producer.SendResult;
import org.apache.rocketmq.common.message.Message;
import org.apache.rocketmq.common.message.MessageExt;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import javax.annotation.PreDestroy;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * DevHelper MQ module end-to-end verification with a REAL rocketmq-client:
 * a DefaultMQProducer + DefaultMQPushConsumer talking the remoting protocol
 * to the embedded DevHelper broker (nameserver localhost:9876).
 */
@RestController
public class MqDemoController {

    private static final String DEMO_TOPIC = "dev-demo-topic";

    @Value("${rocketmq.demo.nameserver:localhost:9876}")
    private String namesrvAddr;

    private DefaultMQProducer producer;
    private DefaultMQPushConsumer consumer;
    private final AtomicBoolean producerStarted = new AtomicBoolean(false);
    private final AtomicBoolean consumerStarted = new AtomicBoolean(false);
    private final ConcurrentLinkedDeque<Map<String, Object>> received = new ConcurrentLinkedDeque<>();
    private volatile String lastError = "";

    @EventListener(ApplicationReadyEvent.class)
    public void start() {
        try {
            producer = new DefaultMQProducer("devhelper-demo-producer");
            producer.setNamesrvAddr(namesrvAddr);
            producer.start();
            producerStarted.set(true);
        } catch (Exception e) {
            lastError = "producer start failed: " + e.getMessage();
        }
        try {
            consumer = new DefaultMQPushConsumer("devhelper-demo-consumer");
            consumer.setNamesrvAddr(namesrvAddr);
            consumer.subscribe(DEMO_TOPIC, "*");
            consumer.registerMessageListener((MessageListenerConcurrently) (msgs, ctx) -> {
                boolean anyFail = false;
                for (MessageExt m : msgs) {
                    String bodyText = new String(m.getBody() == null ? new byte[0] : m.getBody(), StandardCharsets.UTF_8);
                    Map<String, Object> one = new LinkedHashMap<>();
                    one.put("msgId", m.getMsgId());
                    one.put("topic", m.getTopic());
                    one.put("tags", m.getTags());
                    one.put("queueId", m.getQueueId());
                    one.put("queueOffset", m.getQueueOffset());
                    one.put("reconsumeTimes", m.getReconsumeTimes());
                    one.put("body", bodyText);
                    one.put("receivedAt", new Date().toString());
                    received.addFirst(one);
                    // 测试钩子：body 以 retry-fail: 开头的消息模拟消费失败，验证重试/死信链路
                    if (bodyText.startsWith("retry-fail:")) {
                        anyFail = true;
                    }
                }
                while (received.size() > 50) {
                    received.removeLast();
                }
                return anyFail ? ConsumeConcurrentlyStatus.RECONSUME_LATER
                        : ConsumeConcurrentlyStatus.CONSUME_SUCCESS;
            });
            consumer.start();
            consumerStarted.set(true);
        } catch (Exception e) {
            lastError = "consumer start failed: " + e.getMessage();
        }
    }

    @PreDestroy
    public void stop() {
        if (producer != null) {
            producer.shutdown();
        }
        if (consumer != null) {
            consumer.shutdown();
        }
    }

    @PostMapping("/mq-demo/send")
    public Map<String, Object> send(@RequestParam(defaultValue = DEMO_TOPIC) String topic,
                                    @RequestParam(defaultValue = "") String tag,
                                    @RequestParam(defaultValue = "hello from rocketmq-client 5.0.0") String body) {
        Map<String, Object> result = new LinkedHashMap<>();
        if (producer == null || !producerStarted.get()) {
            result.put("error", "producer not started: " + lastError);
            return result;
        }
        try {
            Message msg = new Message(topic, tag.isEmpty() ? null : tag,
                    body.getBytes(StandardCharsets.UTF_8));
            SendResult r = producer.send(msg);
            result.put("status", r.getSendStatus().name());
            result.put("msgId", r.getMsgId());
            result.put("topic", r.getMessageQueue().getTopic());
            result.put("queueId", r.getMessageQueue().getQueueId());
            result.put("queueOffset", r.getQueueOffset());
        } catch (Exception e) {
            result.put("error", e.getClass().getSimpleName() + ": " + e.getMessage());
        }
        return result;
    }

    @GetMapping("/mq-demo/received")
    public Map<String, Object> received() {
        Map<String, Object> result = new LinkedHashMap<>();
        List<Map<String, Object>> list = new ArrayList<>(received);
        result.put("count", list.size());
        result.put("messages", list);
        return result;
    }

    @GetMapping("/mq-demo/status")
    public Map<String, Object> status() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("nameserver", namesrvAddr);
        result.put("producerStarted", producerStarted.get());
        result.put("consumerStarted", consumerStarted.get());
        result.put("topic", DEMO_TOPIC);
        result.put("receivedCount", received.size());
        result.put("lastError", lastError.isEmpty() ? null : lastError);
        return result;
    }
}
