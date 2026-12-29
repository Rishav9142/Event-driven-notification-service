package dev.notifyflow.email;

import jakarta.mail.internet.InternetAddress;
import jakarta.mail.MessagingException;
import org.eclipse.angus.mail.smtp.SMTPAddressFailedException;
import org.junit.jupiter.api.Test;
import org.springframework.mail.MailSendException;

import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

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
