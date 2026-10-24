package br.com.gabinetedigital.delivery;

import org.springframework.stereotype.Component;

/** Development transport: records a simulated receipt without contacting any recipient. */
@Component
public class SimulatedDeliveryGateway implements DeliveryGateway {
    @Override
    public SendReceipt send(DeliveryMessage message) {
        return new SendReceipt("simulated-" + message.deliveryId());
    }
}
