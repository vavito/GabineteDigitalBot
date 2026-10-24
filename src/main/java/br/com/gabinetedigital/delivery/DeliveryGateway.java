package br.com.gabinetedigital.delivery;

import java.util.UUID;

@FunctionalInterface
public interface DeliveryGateway {
    SendReceipt send(DeliveryMessage message);

    record DeliveryMessage(UUID deliveryId, String idempotencyKey, String channel, String recipient,
                           String content, String replyMarkupJson) {
        public DeliveryMessage(UUID deliveryId, String idempotencyKey, String channel, String recipient, String content) {
            this(deliveryId, idempotencyKey, channel, recipient, content, null);
        }
    }
    record SendReceipt(String providerMessageId) {}
}
