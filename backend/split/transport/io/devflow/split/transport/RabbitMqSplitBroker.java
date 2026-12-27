package io.devflow.split.transport;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.rabbitmq.client.AMQP;
import com.rabbitmq.client.BuiltinExchangeType;
import com.rabbitmq.client.Channel;
import com.rabbitmq.client.Connection;
import com.rabbitmq.client.ConnectionFactory;
import com.rabbitmq.client.GetResponse;
import io.devflow.split.contract.transport.BrokerPublishStatus;
import io.devflow.split.contract.transport.ConsumerDeliveryOutcome;
import io.devflow.split.contract.transport.SplitEventEnvelope;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;

/**
 * T-085 D4 Task 6.2/6.3: Real RabbitMQ AMQP 0-9-1 transport implementing design.md §4.3:
 * - Persistent messages (`deliveryMode=2`) and durable queues
 * - Mandatory per-destination direct routing (`devflow.split.events` -> `dest.<destination>`)
 * - Publisher confirms + return listener: CONFIRMED only on positive confirm AND zero return
 * - Private publisher/consumer ACL enforcement via {@link TransportBrokerAcl}
 * - Manual ACK strictly after consumer local transaction commits
 */
public final class RabbitMqSplitBroker implements AutoCloseable {

    public static final String EXCHANGE_NAME = "devflow.split.events";
    public static final String QUEUE_PREFIX = "devflow.split.q.";
    public static final String ROUTING_PREFIX = "dest.";
    private static final String DEAD_LETTER_QUEUE_PREFIX = "devflow.split.dlq.";

    private static final ObjectMapper MAPPER = new ObjectMapper().registerModule(new JavaTimeModule())
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    private final Connection connection;
    private final long confirmTimeoutMs;

    public RabbitMqSplitBroker(String host, int port, String username, String password, long confirmTimeoutMs)
            throws IOException, TimeoutException {
        ConnectionFactory factory = new ConnectionFactory();
        factory.setHost(host);
        factory.setPort(port);
        factory.setUsername(username);
        factory.setPassword(password);
        factory.setConnectionTimeout(4000);
        factory.setHandshakeTimeout(4000);
        this.connection = factory.newConnection("devflow-split-transport");
        this.confirmTimeoutMs = confirmTimeoutMs;
        try (Channel ch = connection.createChannel()) {
            ch.exchangeDeclare(EXCHANGE_NAME, BuiltinExchangeType.DIRECT, true);
        } catch (IOException | TimeoutException | RuntimeException ex) {
            try {
                connection.close();
            } catch (IOException closeError) {
                ex.addSuppressed(closeError);
            }
            throw ex;
        }
    }

    public void declareAndBindDestinationQueue(String destination) throws IOException, TimeoutException {
        try (Channel ch = connection.createChannel()) {
            String queue = queueName(destination);
            ch.queueDeclare(queue, true, false, false, Map.of());
            ch.queueBind(queue, EXCHANGE_NAME, routingKey(destination));
        }
    }

    public void unbindDestinationQueue(String destination) throws IOException, TimeoutException {
        try (Channel ch = connection.createChannel()) {
            ch.queueUnbind(queueName(destination), EXCHANGE_NAME, routingKey(destination));
        }
    }

    /**
     * Publishes a single destination envelope with {@code mandatory=true}, persistent delivery mode,
     * and synchronous publisher confirms. Returns {@link BrokerPublishStatus#CONFIRMED} ONLY when
     * the broker positively confirms AND does not return the message as unroutable.
     */
    public BrokerPublishStatus publishMandatory(SplitEventEnvelope envelope) {
        if (!TransportBrokerAcl.isDestinationPublishAuthorized(
                envelope.producer(), envelope.eventType(), envelope.destination())) {
            return BrokerPublishStatus.ACL_DENIED;
        }
        if (envelope.containsForbiddenPayloadContent()) {
            return BrokerPublishStatus.ACL_DENIED;
        }
        try (Channel ch = connection.createChannel()) {
            byte[] body = MAPPER.writeValueAsBytes(envelope);
            AMQP.BasicProperties props = new AMQP.BasicProperties.Builder()
                    .contentType("application/json")
                    .contentEncoding(StandardCharsets.UTF_8.name())
                    .deliveryMode(2) // persistent
                    .messageId(envelope.eventId().toString())
                    .correlationId(envelope.correlationId().toString())
                    .type(envelope.eventType())
                    .headers(Map.of(
                            "producer", envelope.producer(),
                            "destination", envelope.destination(),
                            "workspaceId", envelope.workspaceId().toString(),
                            "sequenceNumber", envelope.sequenceNumber()))
                    .build();

            return publishConfirmed(ch, EXCHANGE_NAME, routingKey(envelope.destination()), props, body);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return BrokerPublishStatus.NACKED;
        } catch (TimeoutException ex) {
            return BrokerPublishStatus.CONFIRM_TIMEOUT;
        } catch (Exception ex) {
            return BrokerPublishStatus.NACKED;
        }
    }

    private BrokerPublishStatus publishConfirmed(
            Channel ch, String exchange, String key, AMQP.BasicProperties props, byte[] body)
            throws IOException, InterruptedException, TimeoutException {
        ch.confirmSelect();
        AtomicBoolean returned = new AtomicBoolean(false);
        ch.addReturnListener(returnMessage -> returned.set(true));
        ch.basicPublish(exchange, key, true, props, body);
        boolean acked = ch.waitForConfirms(confirmTimeoutMs);
        if (returned.get()) {
            return BrokerPublishStatus.UNROUTABLE_RETURNED;
        }
        return acked ? BrokerPublishStatus.CONFIRMED : BrokerPublishStatus.NACKED;
    }

    /**
     * Pulls one message from the consumer's durable queue with {@code autoAck=false} and ACKs
     * only after {@code handler} commits locally. On {@code CRASHED_BEFORE_ACK} or {@code RETRY_SCHEDULED},
     * NACKs with {@code requeue=true} so RabbitMQ redelivers it.
     */
    public ConsumerDeliveryOutcome consumeOne(
            String consumer,
            Function<SplitEventEnvelope, ConsumerDeliveryOutcome> handler) throws IOException, TimeoutException {
        try (Channel ch = connection.createChannel()) {
            GetResponse response = ch.basicGet(queueName(consumer), false);
            if (response == null) {
                return null;
            }
            long deliveryTag = response.getEnvelope().getDeliveryTag();
            SplitEventEnvelope envelope;
            try {
                envelope = MAPPER.readValue(response.getBody(), SplitEventEnvelope.class);
            } catch (IOException ex) {
                return quarantineDelivery(ch, deliveryTag, consumer, null, "INVALID_ENVELOPE");
            }
            if (envelope == null) {
                return quarantineDelivery(ch, deliveryTag, consumer, null, "INVALID_ENVELOPE");
            }
            if (!TransportBrokerAcl.isConsumeAuthorized(consumer, envelope)) {
                return quarantineDelivery(ch, deliveryTag, consumer, envelope, "ACL_DENIED");
            }
            if (envelope.schemaVersion() != SplitEventEnvelope.CURRENT_SCHEMA_VERSION
                    || envelope.containsForbiddenPayloadContent()) {
                return quarantineDelivery(ch, deliveryTag, consumer, envelope, "INVALID_OR_POISON_ENVELOPE");
            }
            ConsumerDeliveryOutcome outcome = handler.apply(envelope);
            if (outcome == null
                    || outcome == ConsumerDeliveryOutcome.CRASHED_BEFORE_ACK
                    || outcome == ConsumerDeliveryOutcome.RETRY_SCHEDULED) {
                ch.basicNack(deliveryTag, false, true);
            } else {
                ch.basicAck(deliveryTag, false);
            }
            return outcome;
        }
    }

    private ConsumerDeliveryOutcome quarantineDelivery(
            Channel consumerChannel, long deliveryTag, String consumer, SplitEventEnvelope envelope, String reason)
            throws IOException, TimeoutException {
        String queue = DEAD_LETTER_QUEUE_PREFIX + consumer;
        byte[] marker = MAPPER.writeValueAsBytes(Map.of("reason", reason, "redacted", true));
        AMQP.BasicProperties props = new AMQP.BasicProperties.Builder()
                .contentType("application/json")
                .deliveryMode(2)
                .messageId(envelope == null ? null : envelope.eventId().toString())
                .correlationId(envelope == null ? null : envelope.correlationId().toString())
                .build();
        try (Channel publisher = connection.createChannel()) {
            publisher.queueDeclare(queue, true, false, false, Map.of());
            if (publishConfirmed(publisher, "", queue, props, marker) != BrokerPublishStatus.CONFIRMED) {
                throw new IOException("Split transport dead-letter publish was not confirmed");
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IOException("Split transport dead-letter publish interrupted", ex);
        }
        consumerChannel.basicNack(deliveryTag, false, false);
        return ConsumerDeliveryOutcome.QUARANTINED;
    }

    public static String queueName(String destination) {
        return QUEUE_PREFIX + destination;
    }

    public static String routingKey(String destination) {
        return ROUTING_PREFIX + destination;
    }

    @Override
    public void close() throws IOException {
        if (connection != null && connection.isOpen()) {
            connection.close();
        }
    }
}
