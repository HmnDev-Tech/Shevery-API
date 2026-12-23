package com.hamondev.shevery.api.flow;

import java.util.concurrent.TimeoutException;

/**
 * The caller's deadline elapsed before the Shevery handshake completed.
 * Other clients can still observe the shared connection. No operation is replayed.
 */
public final class ConnectionTimeoutException extends TimeoutException {
    ConnectionTimeoutException(long timeoutMillis) {
        super("Shevery handshake did not complete within " + timeoutMillis + " ms");
    }
}
