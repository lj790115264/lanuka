package com.lanuka.devhelper.es;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.UncheckedIOException;

/**
 * Shared Jackson mapper for the ES module. Documents are plain Maps end to end,
 * so a single configured mapper serves the protocol layer, the store snapshots
 * and the admin API alike.
 */
public final class EsJson {

    public static final ObjectMapper MAPPER = new ObjectMapper();

    private EsJson() {
    }

    /** Serializes to compact JSON bytes; Map/POJO inputs only. */
    public static byte[] valueToBytes(Object value) {
        try {
            return MAPPER.writeValueAsBytes(value);
        } catch (JsonProcessingException e) {
            throw new UncheckedIOException(e);
        }
    }
}
