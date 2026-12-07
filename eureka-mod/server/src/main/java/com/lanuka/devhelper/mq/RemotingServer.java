package com.lanuka.devhelper.mq;

import io.netty.bootstrap.ServerBootstrap;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.channel.socket.SocketChannel;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import io.netty.util.concurrent.DefaultThreadFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.function.BiConsumer;

/**
 * Shared Netty plumbing for both the NameServer and Broker listeners:
 * frame decoding ([4B total][4B headerLen|serializeType][header JSON][body]),
 * JSON-only serialization, and response writing.
 */
public class RemotingServer {

    private static final Logger log = LoggerFactory.getLogger(RemotingServer.class);

    private final int port;
    private final String name;
    private final BiConsumer<Channel, Decoded> dispatcher;
    private EventLoopGroup bossGroup;
    private EventLoopGroup workerGroup;
    private Channel serverChannel;

    public RemotingServer(String name, int port, BiConsumer<Channel, Decoded> dispatcher) {
        this.name = name;
        this.port = port;
        this.dispatcher = dispatcher;
    }

    public void start() throws InterruptedException {
        bossGroup = new NioEventLoopGroup(1, new DefaultThreadFactory(name + "-boss"));
        workerGroup = new NioEventLoopGroup(4, new DefaultThreadFactory(name + "-worker"));
        ServerBootstrap b = new ServerBootstrap();
        b.group(bossGroup, workerGroup)
                .channel(NioServerSocketChannel.class)
                .childHandler(new ChannelInitializer<SocketChannel>() {
                    @Override
                    protected void initChannel(SocketChannel ch) {
                        ch.pipeline().addLast(new FrameDecoder(), new DispatchHandler(RemotingServer.this));
                    }
                });
        serverChannel = b.bind(port).sync().channel();
        log.info("[MQ] {} listening on port {}", name, port);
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
        log.info("[MQ] {} stopped", name);
    }

    /** Writes a response frame to the channel; failures are logged, never thrown. */
    public static void respond(Channel channel, RemotingCommand response, byte[] body) {
        try {
            byte[] header = response.encodeHeader();
            int total = 4 + header.length + (body == null ? 0 : body.length);
            ByteBuf buf = Unpooled.buffer(total);
            buf.writeInt(total);
            buf.writeInt(header.length & 0x00FFFFFF); // serialize type JSON = 0 in high byte
            buf.writeBytes(header);
            if (body != null) {
                buf.writeBytes(body);
            }
            channel.writeAndFlush(buf);
        } catch (IOException e) {
            log.warn("[MQ] failed to encode response to {}: {}", channel.remoteAddress(), e.getMessage());
        }
    }

    /** One RocketMQ remoting frame: strips the outer length, keeps header+body. */
    static class FrameDecoder extends io.netty.handler.codec.LengthFieldBasedFrameDecoder {
        FrameDecoder() {
            super(16 * 1024 * 1024, 0, 4, 0, 4);
        }

        @Override
        protected Object decode(ChannelHandlerContext ctx, ByteBuf in) throws Exception {
            ByteBuf frame = (ByteBuf) super.decode(ctx, in);
            if (frame == null) {
                return null;
            }
            int headerField = frame.readInt();
            int serializeType = (headerField >>> 24) & 0xFF;
            int headerLen = headerField & 0x00FFFFFF;
            byte[] header = new byte[headerLen];
            frame.readBytes(header);
            byte[] body = new byte[frame.readableBytes()];
            frame.readBytes(body);
            if (serializeType != 0) { // JSON serialization only
                log.warn("[MQ] unsupported serialize type {} from {}", serializeType, ctx.channel().remoteAddress());
                return null;
            }
            Decoded d = new Decoded(RemotingCommand.decode(header), body);
            log.info("[MQ] frame from {}: code={} opaque={} headerLen={} bodyLen={} header={}",
                    ctx.channel().remoteAddress(), d.command.getCode(), d.command.getOpaque(),
                    headerLen, body.length, new String(header, StandardCharsets.UTF_8));
            return d;
        }
    }

    /** decoded header + raw body pair handed to the dispatcher. */
    public static class Decoded {
        public final RemotingCommand command;
        public final byte[] body;

        Decoded(RemotingCommand command, byte[] body) {
            this.command = command;
            this.body = body;
        }
    }

    static class DispatchHandler extends SimpleChannelInboundHandler<Decoded> {
        private final RemotingServer owner;

        DispatchHandler(RemotingServer owner) {
            this.owner = owner;
        }

        @Override
        protected void channelRead0(ChannelHandlerContext ctx, Decoded msg) {
            try {
                owner.dispatcher.accept(ctx.channel(), msg);
            } catch (Exception e) {
                log.warn("[MQ] dispatch error for code {} from {}: {}",
                        msg.command.getCode(), ctx.channel().remoteAddress(), e.getMessage(), e);
            }
        }

        @Override
        public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
            log.debug("[MQ] channel error {}: {}", ctx.channel().remoteAddress(), cause.getMessage());
            ctx.close();
        }
    }
}
