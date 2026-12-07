package com.lanuka.demo;

import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;

/**
 * Standard Feign usage: resolves "echo-svc" through discovery.
 * Point a manually-registered service named ECHO-SVC at any reachable HTTP
 * endpoint serving /ping and this client calls it - no code changes needed.
 */
@FeignClient(name = "echo-svc")
public interface EchoClient {

    @GetMapping("/ping")
    String ping();
}
