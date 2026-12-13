package dev.treyer.sagapay.fraud.application.port.out;

/** Records a fraud result to publish, in the transaction of the decision it reports. */
public interface FraudResultPublishingPort {

    void enqueue(OutgoingFraudResultEvent result);
}
