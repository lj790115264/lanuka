package com.lanuka.devhelper.es.http;

import io.netty.bootstrap.ServerBootstrap;
import io.netty.channel.Channel;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.channel.socket.SocketChannel;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import io.netty.handler.codec.http.HttpObjectAggregator;
import io.netty.handler.codec.http.HttpServerCodec;
import io.netty.util.concurrent.DefaultThreadFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Netty HTTP listener for the embedded ES server (mirrors the MQ RemotingServer
 * plumbing, but speaks HTTP: codec + full-request aggregation + the ES handler).
 */
public class EsHttpServer {

    private static final Logger log = LoggerFactory.getLogger(EsHttpServer.class);

    private final String name;
    private final int port;
    private final EsHttpHandler handler;
    private EventLoopGroup bossGroup;
    private EventLoopGroup workerGroup;
    private Channel serverChannel;

    public EsHttpServer(String name, int port, EsHttpHandler handler) {
        this.name = name;
        this.port = port;
        this.handler = handler;
    }

    public void start() throws InterruptedException {
        bossGroup = new NioEventLoopGroup(1, new DefaultThreadFactory(name + "-boss"));
        workerGroup = new NioEventLoopGroup(2, new DefaultThreadFactory(name + "-worker"));
        ServerBootstrap b = new ServerBootstrap();
        b.group(bossGroup, workerGroup)
                .channel(NioServerSocketChannel.class)
                .childHandler(new ChannelInitializer<SocketChannel>() {
                    @Override
                    protected void initChannel(SocketChannel ch) {
                        ch.pipeline().addLast(
                                new HttpServerCodec(),
                                new HttpObjectAggregator(16 * 1024 * 1024),
                                handler);
                    }
                });
        serverChannel = b.bind(port).sync().channel();
        log.info("[ES] {} listening on port {}", name, port);
    }

    public void stop() {
        if (serverChannel != null) {
            serverChannel.close();
        }
        if (bossGroup != null) {
            bossGroup.shutdownGracefully();
        }
        if (workerGroup != null) {
            workerGroup.shutdownGracefully();
        }
        log.info("[ES] {} stopped", name);
    }
}
