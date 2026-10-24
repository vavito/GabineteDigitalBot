package br.com.gabinetedigital.delivery;

import java.time.Duration;
import java.util.Optional;
import org.springframework.stereotype.Service;

/** Claims in one transaction, performs the transport call outside it, then persists the outcome. */
@Service
public class DeliveryDispatcher {
    private static final Duration MAX_RETRY_DELAY = Duration.ofDays(365);
    private final DeliveryService deliveries;
    private final DeliveryGateway gateway;

    public DeliveryDispatcher(DeliveryService deliveries, DeliveryGateway gateway) {
        this.deliveries = deliveries;
        this.gateway = gateway;
    }

    public Optional<DeliveryRecord> dispatchNext(Duration lease, Duration retryDelay) {
        return dispatchNext(null, lease, retryDelay);
    }

    public Optional<DeliveryRecord> dispatchNext(String channel, Duration lease, Duration retryDelay) {
        if (retryDelay == null || retryDelay.isNegative() || retryDelay.compareTo(MAX_RETRY_DELAY) > 0)
            throw new IllegalArgumentException("Reagendamento deve ficar entre zero e 365 dias.");
        Optional<DeliveryRecord> claimed = deliveries.claimNext(channel, lease);
        if (claimed.isEmpty()) return Optional.empty();

        DeliveryRecord delivery = claimed.get();
        DeliveryGateway.DeliveryMessage message = new DeliveryGateway.DeliveryMessage(delivery.id(),
            delivery.idempotencyKey(), delivery.channel(), delivery.recipient(), delivery.content(), delivery.replyMarkupJson());
        DeliveryGateway.SendReceipt receipt;
        try {
            receipt = gateway.send(message);
        } catch (DeliveryFailure failure) {
            return Optional.of(deliveries.recordFailure(delivery.id(), delivery.claimToken(), failure.certainty(),
                retryDelay, failure.getMessage()));
        } catch (RuntimeException unexpected) {
            return Optional.of(deliveries.recordFailure(delivery.id(), delivery.claimToken(),
                DeliveryFailure.Certainty.UNCERTAIN, retryDelay,
                "Falha nao classificada no transporte; o resultado da entrega e incerto."));
        }
        if (receipt == null) {
            return Optional.of(deliveries.recordFailure(delivery.id(), delivery.claimToken(),
                DeliveryFailure.Certainty.UNCERTAIN, retryDelay,
                "O transporte nao confirmou o resultado da entrega."));
        }
        return Optional.of(deliveries.markSent(delivery.id(), delivery.claimToken(), receipt.providerMessageId()));
    }
}
