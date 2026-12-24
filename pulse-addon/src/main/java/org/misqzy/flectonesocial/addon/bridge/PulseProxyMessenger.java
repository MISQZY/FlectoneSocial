package org.misqzy.flectonesocial.addon.bridge;

import net.flectone.pulse.annotation.Pulse;
import net.flectone.pulse.constant.ModuleName;
import net.flectone.pulse.listener.PulseListener;
import net.flectone.pulse.model.entity.FPlayer;
import net.flectone.pulse.model.event.Event;
import net.flectone.pulse.model.event.message.ProxyMessageEvent;
import net.flectone.pulse.platform.registry.ProxyRegistry;
import net.flectone.pulse.platform.sender.ProxySender;
import net.flectone.pulse.service.FPlayerService;
import org.misqzy.flectonesocial.common.log.PluginLog;
import org.misqzy.flectonesocial.common.network.NetworkMessenger;
import org.misqzy.flectonesocial.common.network.SyncMessage;
import org.misqzy.flectonesocial.common.network.SyncMessageCodec;

import java.io.IOException;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.logging.Logger;

/**
 * {@link NetworkMessenger} implementation running natively over FlectonePulse's
 * {@link ProxySender} and {@link ProxyMessageEvent} (Velocity, BungeeCord, and Redis).
 */
public final class PulseProxyMessenger implements NetworkMessenger, PulseListener {

    private final Logger logger;
    private volatile ProxyRegistry proxyRegistry;
    private volatile ProxySender proxySender;
    private volatile FPlayerService fPlayerService;
    private volatile Consumer<SyncMessage> incomingHandler;
    private volatile boolean active = true;

    public PulseProxyMessenger(Logger logger) {
        this.logger = logger;
    }

    public void attach(ProxyRegistry proxyRegistry, ProxySender proxySender, FPlayerService fPlayerService) {
        this.proxyRegistry = proxyRegistry;
        this.proxySender = proxySender;
        this.fPlayerService = fPlayerService;
        this.active = true;
    }

    public void deactivate() {
        this.active = false;
    }

    @Override
    public boolean isEnabled() {
        if (!active) return false;
        ProxyRegistry registry = this.proxyRegistry;
        return registry != null && registry.hasEnabledProxy();
    }

    @Override
    public void send(SyncMessage message) {
        if (!active) return;
        ProxySender sender = this.proxySender;
        FPlayerService players = this.fPlayerService;
        if (sender == null || players == null || !isEnabled()) return;

        FPlayer origin = players.getConsole();
        try {
            sender.send(origin, ModuleName.ADDON, out -> SyncMessageCodec.writeTo(message, out), UUID.randomUUID());
        } catch (RuntimeException e) {
            PluginLog.warn(logger, "sending FlectonePulse proxy sync message", e);
        }
    }

    @Override
    public void setIncomingHandler(Consumer<SyncMessage> handler) {
        this.incomingHandler = handler;
    }

    @Pulse
    public Event onProxyMessage(ProxyMessageEvent event) {
        if (!active || event.cancelled() || event.processed() || event.sentByThisServer()) return event;
        if (event.name() != ModuleName.ADDON) return event;

        byte[] payload = event.payload();
        if (payload == null || payload.length == 0) return event;

        try {
            SyncMessage decoded = SyncMessageCodec.decode(payload);
            if (decoded == null) return event; // Not our addon's packet
            Consumer<SyncMessage> handler = this.incomingHandler;
            if (handler != null) {
                handler.accept(decoded);
            }
            return event.withProcessed(true);
        } catch (IOException | RuntimeException e) {
            PluginLog.warn(logger, "decoding FlectonePulse proxy sync message", e);
            return event;
        }
    }
}
