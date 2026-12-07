package com.lanuka.devhelper.mq;

import io.netty.channel.Channel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * NameServer side of the fake cluster. Route table is a single static broker;
 * any topic query auto-vivifies a route (equivalent to autoCreateTopicEnabled=true).
 */
public class NameServerHandler {

    private static final Logger log = LoggerFactory.getLogger(NameServerHandler.class);

    // Request codes handled here
    public static final int GET_ROUTEINFO_BY_TOPIC = 105;
    public static final int GET_BROKER_CLUSTER_INFO = 106;
    public static final int UNREGISTER_CLIENT = 35;
    public static final int REGISTER_BROKER = 103;

    // Response codes
    public static final int RESPONSE_SUCCESS = 0;
    public static final int REQUEST_CODE_NOT_SUPPORTED = 3;

    private final InMemoryMqBroker broker;

    public NameServerHandler(InMemoryMqBroker broker) {
        this.broker = broker;
    }

    public void dispatch(Channel channel, RemotingServer.Decoded msg) {
        RemotingCommand req = msg.command;
        switch (req.getCode()) {
            case GET_ROUTEINFO_BY_TOPIC:
                handleGetRoute(channel, req);
                break;
            case GET_BROKER_CLUSTER_INFO:
                RemotingServer.respond(channel,
                        RemotingCommand.responseTo(req, RESPONSE_SUCCESS, null, null),
                        clusterInfoJson().getBytes(StandardCharsets.UTF_8));
                break;
            case UNREGISTER_CLIENT:
            case REGISTER_BROKER:
                RemotingServer.respond(channel, RemotingCommand.simpleResponseTo(req, RESPONSE_SUCCESS), null);
                break;
            default:
                log.debug("[MQ-NS] unhandled code {} from {}", req.getCode(), channel.remoteAddress());
                RemotingServer.respond(channel,
                        RemotingCommand.responseTo(req, REQUEST_CODE_NOT_SUPPORTED, null,
                                "devhelper nameserver: unsupported code " + req.getCode()),
                        null);
        }
    }

    private void handleGetRoute(Channel channel, RemotingCommand req) {
        String topic = req.ext("topic");
        if (topic == null || topic.isEmpty()) {
            RemotingServer.respond(channel,
                    RemotingCommand.responseTo(req, 17 /* TOPIC_NOT_EXIST */, null, "topic is empty"), null);
            return;
        }
        broker.getOrCreateTopic(topic);
        String body = routeJson(topic);
        if (log.isDebugEnabled()) {
            log.debug("[MQ-NS] route for {} -> {}", topic, body);
        }
        RemotingServer.respond(channel,
                RemotingCommand.responseTo(req, RESPONSE_SUCCESS, null, null),
                body.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * TopicRouteData JSON exactly as the client's fastjson deserializer expects:
     * QueueData{brokerName, readQueueNums, writeQueueNums, perm, topicSysFlag},
     * BrokerData{cluster, brokerName, brokerAddrs:{\"0\":addr}}, filterServerTable.
     */
    private String routeJson(String topic) {
        InMemoryMqBroker b = broker;
        int queues = InMemoryMqBroker.QUEUE_COUNT;
        return "{"
                + "\"queueDatas\":[{"
                + "\"brokerName\":\"" + b.getBrokerName() + "\","
                + "\"readQueueNums\":" + queues + ","
                + "\"writeQueueNums\":" + queues + ","
                + "\"perm\":6,"
                + "\"topicSysFlag\":0"
                + "}],"
                + "\"brokerDatas\":[{"
                + "\"cluster\":\"DefaultCluster\","
                + "\"brokerName\":\"" + b.getBrokerName() + "\","
                + "\"brokerAddrs\":{\"" + InMemoryMqBroker.MASTER_BROKER_ID + "\":\"" + b.brokerAddress() + "\"}"
                + "}],"
                + "\"filterServerTable\":{}"
                + "}";
    }

    private String clusterInfoJson() {
        return "{"
                + "\"brokerAddrTable\":{\"" + broker.getBrokerName() + "\":{"
                + "\"cluster\":\"DefaultCluster\","
                + "\"brokerName\":\"" + broker.getBrokerName() + "\","
                + "\"brokerAddrs\":{\"" + InMemoryMqBroker.MASTER_BROKER_ID + "\":\"" + broker.brokerAddress() + "\"}"
                + "}},"
                + "\"clusterAddrTable\":{\"DefaultCluster\":[\"" + broker.getBrokerName() + "\"]}"
                + "}";
    }
}
