package com.lanuka.devhelper.mq;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.zip.CRC32;

/**
 * Encodes messages into the commitlog-style binary format that the RocketMQ
 * client's MessageDecoder.decode(..., isClient=true) expects in PULL response
 * bodies. Layout per record (verified against 4.9.x / 5.0.0 sources):
 *
 * <pre>
 * TOTALSIZE i32 | MAGICCODE i32 (-626843481, validated by 5.0.0) | BODYCRC i32
 * QUEUEID i32 | FLAG i32 | QUEUEOFFSET i64 | PHYSICALOFFSET i64 | SYSFLAG i32
 * BORNTIMESTAMP i64 | BORNHOST 4B ip + i32 port | STORETIMESTAMP i64
 * STOREHOST 4B ip + i32 port | RECONSUMETIMES i32 | PreparedTransactionOffset i64
 * BODY i32 len + bytes | TOPIC 1B len + bytes | PROPERTIES i16 len + bytes
 * </pre>
 */
public final class MessageBodyEncoder {

    private MessageBodyEncoder() {
    }

    public static byte[] encodeAll(InMemoryMqBroker broker, List<MqMessage> messages) {
        int total = 0;
        byte[][] records = new byte[messages.size()][];
        for (int i = 0; i < messages.size(); i++) {
            records[i] = encodeOne(broker, messages.get(i));
            total += records[i].length;
        }
        ByteBuffer buf = ByteBuffer.allocate(total);
        for (byte[] r : records) {
            buf.put(r);
        }
        return buf.array();
    }

    private static byte[] encodeOne(InMemoryMqBroker broker, MqMessage msg) {
        byte[] body = msg.body == null ? new byte[0] : msg.body;
        byte[] topicBytes = msg.topic.getBytes(StandardCharsets.UTF_8);
        String propsStr = MqMessage.serializeProperties(msg.properties);
        byte[] propsBytes = propsStr.getBytes(StandardCharsets.UTF_8);

        CRC32 crc = new CRC32();
        crc.update(body);
        long bodyCrc = crc.getValue();

        int recordSize = 84 + (4 + body.length) + (1 + topicBytes.length) + (2 + propsBytes.length);

        ByteBuffer buf = ByteBuffer.allocate(recordSize);
        buf.putInt(recordSize);                                // TOTALSIZE
        buf.putInt(-626843481);                                // MAGICCODE (0xDAA320A7)
        buf.putInt((int) bodyCrc);                             // BODYCRC
        buf.putInt(msg.queueId);                               // QUEUEID
        buf.putInt(msg.flag);                                  // FLAG
        buf.putLong(msg.queueOffset);                          // QUEUEOFFSET
        buf.putLong(msg.physicalOffset);                       // PHYSICALOFFSET
        buf.putInt(msg.sysFlag);                               // SYSFLAG
        buf.putLong(msg.bornTimestamp);                        // BORNTIMESTAMP
        buf.put(broker.getStoreHostIp());                      // BORNHOST ip
        buf.putInt(broker.getStoreHostPort());                 // BORNHOST port
        buf.putLong(msg.storeTimestamp);                       // STORETIMESTAMP
        buf.put(broker.getStoreHostIp());                      // STOREHOST ip
        buf.putInt(broker.getStoreHostPort());                 // STOREHOST port
        buf.putInt(msg.reconsumeTimes);                        // RECONSUMETIMES
        buf.putLong(0L);                                       // PreparedTransactionOffset
        buf.putInt(body.length);                               // BODY len
        buf.put(body);                                         // BODY
        buf.put((byte) topicBytes.length);                     // TOPIC len (1B)
        buf.put(topicBytes);                                   // TOPIC
        buf.putShort((short) propsBytes.length);               // PROPERTIES len (2B)
        buf.put(propsBytes);                                   // PROPERTIES

        if (buf.hasRemaining()) {
            throw new IllegalStateException("mq message record size mismatch: wrote "
                    + buf.position() + " of " + recordSize);
        }
        return buf.array();
    }
}
