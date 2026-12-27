-- Failed broker deliveries keep their retry budget across consumer restarts.
CREATE TABLE split_transport_consumer_retries (
    consumer TEXT NOT NULL,
    event_id UUID NOT NULL,
    attempts INTEGER NOT NULL CHECK (attempts BETWEEN 1 AND 5),
    PRIMARY KEY (consumer, event_id)
);
