package dev.treyer.sagapay.gateway.filter;

import dev.treyer.sagapay.gateway.LogFields;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.InetAddress;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.LongSupplier;

import static net.logstash.logback.argument.StructuredArguments.kv;

/**
 * Tells an operator which addresses the limit refuses: one line per address and interval, however
 * many of its requests are refused. The memory, and with it the number of lines, is bounded: once
 * full, a new address is written only when the interval of a remembered one has ended.
 */
public final class RefusedAddressLog {

    private static final Logger log = LoggerFactory.getLogger(RefusedAddressLog.class);

    private final long intervalNanos;
    private final int maxAddresses;
    private final LongSupplier nanoTime;
    // In the order the lines were written, so the intervals that have ended are at its head.
    private final Map<InetAddress, Long> lineWrittenAtNanosByAddress = new LinkedHashMap<>();

    public RefusedAddressLog(Duration interval, int maxAddresses, LongSupplier nanoTime) {
        this.intervalNanos = interval.toNanos();
        this.maxAddresses = maxAddresses;
        this.nanoTime = nanoTime;
    }

    void recordRefusal(InetAddress address) {
        if (isDue(address)) {
            log.warn(
                    "requests refused, address above its limit",
                    kv(LogFields.CLIENT_ADDRESS, address.getHostAddress()));
        }
    }

    int countRememberedAddresses() {
        synchronized (lineWrittenAtNanosByAddress) {
            return lineWrittenAtNanosByAddress.size();
        }
    }

    private boolean isDue(InetAddress address) {
        synchronized (lineWrittenAtNanosByAddress) {
            long now = nanoTime.getAsLong();
            var oldestFirst = lineWrittenAtNanosByAddress.values().iterator();
            while (oldestFirst.hasNext() && now - oldestFirst.next() >= intervalNanos) {
                oldestFirst.remove();
            }
            if (lineWrittenAtNanosByAddress.containsKey(address)
                    || lineWrittenAtNanosByAddress.size() >= maxAddresses) {
                return false;
            }
            lineWrittenAtNanosByAddress.put(address, now);
            return true;
        }
    }
}
