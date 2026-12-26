package io.devflow.split.transport;

import io.devflow.split.contract.transport.EventClassification;
import io.devflow.split.contract.transport.SplitEventEnvelope;
import java.util.Optional;

/**
 * Private publisher and consumer ACL enforcement per design.md §4.3 & Appendix C.
 */
public final class TransportBrokerAcl {

    private TransportBrokerAcl() {
    }

    public static EventClassification requirePublishAuthorized(String producer, String eventType) {
        if (producer == null || producer.isBlank()) {
            throw new IllegalArgumentException("Producer identity is required");
        }
        Optional<EventClassification> found = EventClassification.findByWireName(eventType);
        if (found.isEmpty()) {
            throw new IllegalArgumentException("Unclassified event type refused: " + eventType);
        }
        EventClassification classification = found.get();
        if (!classification.isDistributed()) {
            throw new IllegalStateException(
                    "Non-distributed event cannot be published to broker: " + classification.wireName());
        }
        if (!classification.allowedInDemo()) {
            throw new IllegalStateException(
                    "Deferred or closed event cannot be published in restricted profile: " + classification.wireName());
        }
        if (!classification.allowedProducers().contains(producer)) {
            throw new IllegalStateException(
                    "ACL_DENIED: producer '" + producer + "' cannot publish '" + classification.wireName() + "'");
        }
        return classification;
    }

    public static boolean isDestinationPublishAuthorized(String producer, String eventType, String destination) {
        Optional<EventClassification> found = EventClassification.findByWireName(eventType);
        if (found.isEmpty()) {
            return false;
        }
        EventClassification classification = found.get();
        return classification.isDistributed()
                && classification.allowedInDemo()
                && classification.allowedProducers().contains(producer)
                && classification.destinations().contains(destination);
    }

    public static boolean isConsumeAuthorized(String consumer, SplitEventEnvelope envelope) {
        if (consumer == null || consumer.isBlank() || envelope == null) {
            return false;
        }
        Optional<EventClassification> found = EventClassification.findByWireName(envelope.eventType());
        if (found.isEmpty()) {
            return false;
        }
        EventClassification classification = found.get();
        return classification.isDistributed()
                && classification.allowedInDemo()
                && classification.allowedProducers().contains(envelope.producer())
                && classification.destinations().contains(consumer)
                && consumer.equals(envelope.destination());
    }
}
