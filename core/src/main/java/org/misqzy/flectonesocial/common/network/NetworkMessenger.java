package org.misqzy.flectonesocial.common.network;

import java.util.function.Consumer;

/**
 * Cross-server synchronization transport (backed by FlectonePulse's {@code ProxySender} /
 * {@code ProxyMessageEvent}, which spans Velocity, BungeeCord, and Redis).
 */
public interface NetworkMessenger {

    NetworkMessenger DISABLED = new NetworkMessenger() {
        @Override
        public boolean isEnabled() {
            return false;
        }

        @Override
        public void send(SyncMessage message) {
            // no-op
        }

        @Override
        public void setIncomingHandler(Consumer<SyncMessage> handler) {
            // no-op
        }
    };

    boolean isEnabled();

    void send(SyncMessage message);

    void setIncomingHandler(Consumer<SyncMessage> handler);
}
