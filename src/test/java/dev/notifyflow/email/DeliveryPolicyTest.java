package dev.notifyflow.email;

import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.SocketTimeoutException;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import org.eclipse.angus.mail.smtp.SMTPAddressFailedException;
import org.eclipse.angus.mail.util.MailConnectException;
import org.eclipse.angus.mail.util.SocketConnectException;
import org.junit.jupiter.api.Test;
import org.springframework.mail.MailSendException;

import jakarta.mail.MessagingException;
import jakarta.mail.internet.InternetAddress;

class DeliveryPolicyTest {
    @Test
    void refusedConnectionsUseBoundedBackoff() {
        var error = new MailSendException("Connect", new ConnectException());
        assertThat(DeliveryPolicy.classify(error, 1).delaySeconds()).isBetween(10, 12);
        assertThat(DeliveryPolicy.classify(error, 2).delaySeconds()).isBetween(60, 62);
        assertThat(DeliveryPolicy.classify(error, 3).delaySeconds()).isBetween(300, 302);
        assertThat(DeliveryPolicy.classify(error, 4).state()).isEqualTo("FAILED");
    }

    @Test
    void retriesConnectionsWrappedInMailExceptions() {
        var mailFailure = new MessagingException("Could not connect");
        mailFailure.setNextException(new ConnectException("Connection refused"));
        var error = new MailSendException(Map.of("message", mailFailure));

        assertThat(DeliveryPolicy.classify(error, 1).state()).isEqualTo("RETRY_WAIT");
    }

    @Test
    void connectTimeoutBeforeSmtpDataUsesBoundedRetries() {
        var timeout = new SocketTimeoutException("Connect timed out");
        var connect = new MailConnectException(
                new SocketConnectException("SMTP", timeout, "mailpit", 1025, 3000));
        var error = new MailSendException("Mail server connection failed", connect, Map.of("message", connect));
        var first = DeliveryPolicy.classify(error, 1);
        assertThat(first.state()).isEqualTo("RETRY_WAIT");
        assertThat(first.error()).isEqualTo("CONNECTION_FAILED");
        assertThat(first.delaySeconds()).isBetween(10, 12);
        assertThat(DeliveryPolicy.classify(error, 4))
                .isEqualTo(new DeliveryPolicy("FAILED", "CONNECTION_FAILED", null));
    }

    @Test
    void unreachableMailServerIsRetryable() {
        var error = new MailSendException(Map.of("message", new NoRouteToHostException()));
        assertThat(DeliveryPolicy.classify(error, 1).state()).isEqualTo("RETRY_WAIT");
    }

    @Test
    void readTimeoutInFailedMessageStillRequiresReview() {
        var error = new MailSendException(Map.of("message", new SocketTimeoutException("Read timed out")));
        assertThat(DeliveryPolicy.classify(error, 1))
                .isEqualTo(new DeliveryPolicy("UNKNOWN", "UNCERTAIN_SEND", null));
    }

    @Test
    void lostResponseRequiresReview() {
        var result = DeliveryPolicy.classify(new SocketTimeoutException(), 1);
        assertThat(result.state()).isEqualTo("UNKNOWN");
        assertThat(result.delaySeconds()).isNull();
    }

    @Test
    void rejectsPermanentRecipientFailuresWithoutRetry() throws Exception {
        var smtp = new SMTPAddressFailedException(new InternetAddress("user@example.test"), "RCPT", 550, "rejected");
        var error = new MailSendException(Map.of("message", smtp));
        assertThat(DeliveryPolicy.classify(error, 1)).isEqualTo(new DeliveryPolicy("FAILED", "SMTP_550", null));
    }

    @Test
    void transientSmtpRejectionCanRecover() throws Exception {
        var smtp = new SMTPAddressFailedException(new InternetAddress("user@example.test"), "RCPT", 451, "busy");
        assertThat(DeliveryPolicy.classify(smtp, 1).state()).isEqualTo("RETRY_WAIT");
    }
}