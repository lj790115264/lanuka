package com.lanuka.demo;

import org.springframework.cloud.client.ServiceInstance;
import org.springframework.cloud.client.discovery.DiscoveryClient;
import org.springframework.cloud.client.loadbalancer.LoadBalancerClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.RestTemplate;

import java.net.URI;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
public class DemoController {

    private final DiscoveryClient discoveryClient;
    private final LoadBalancerClient loadBalancerClient;
    private final EchoClient echoClient;
    private final RestTemplate http = new RestTemplate();

    public DemoController(DiscoveryClient discoveryClient, LoadBalancerClient loadBalancerClient,
                          EchoClient echoClient) {
        this.discoveryClient = discoveryClient;
        this.loadBalancerClient = loadBalancerClient;
        this.echoClient = echoClient;
    }

    /** This app's own endpoint - the manual service can point at it for a full loop. */
    @GetMapping("/ping")
    public Map<String, Object> ping() {
        Map<String, Object> result = new HashMap<>();
        result.put("pong", true);
        result.put("from", "sample-client");
        return result;
    }

    /** All services visible through discovery (real clients + manually added). */
    @GetMapping("/services")
    public Map<String, Object> services() {
        Map<String, Object> result = new HashMap<>();
        result.put("services", discoveryClient.getServices());
        return result;
    }

    /** Instances registered under one service name. */
    @GetMapping("/instances/{serviceName}")
    public Map<String, Object> instances(@PathVariable String serviceName) {
        Map<String, Object> result = new LinkedHashMap<>();
        List<ServiceInstance> list = discoveryClient.getInstances(serviceName);
        result.put("serviceName", serviceName);
        result.put("count", list.size());
        List<Map<String, Object>> instances = new ArrayList<>();
        for (ServiceInstance si : list) {
            Map<String, Object> one = new LinkedHashMap<>();
            one.put("instanceId", si.getInstanceId());
            one.put("host", si.getHost());
            one.put("port", si.getPort());
            one.put("uri", si.getUri().toString());
            instances.add(one);
        }
        result.put("instances", instances);
        return result;
    }

    /**
     * Calls GET /ping on any service selected by NAME through the load balancer -
     * works for genuinely registered apps and for manually-registered addresses alike.
     */
    @GetMapping("/call/{serviceName}")
    public Map<String, Object> call(@PathVariable String serviceName) {
        ServiceInstance instance = loadBalancerClient.choose(serviceName);
        Map<String, Object> result = new LinkedHashMap<>();
        if (instance == null) {
            result.put("error", "no instance found for " + serviceName
                    + " - register an app with that name or add a manual service");
            result.put("services", discoveryClient.getServices());
            return result;
        }
        URI uri = instance.getUri();
        result.put("target", uri + "/ping");
        try {
            result.put("response", http.getForObject(uri.resolve("/ping"), Map.class));
        } catch (Exception e) {
            result.put("responseError", e.getMessage());
        }
        return result;
    }

    /** Fixed Feign path to echo-svc - proves the standard @FeignClient flow works. */
    @GetMapping("/feign-ping")
    public Map<String, Object> feignPing() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("via", "openfeign -> echo-svc");
        result.put("response", echoClient.ping());
        return result;
    }
}
