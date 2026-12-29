package dev.notifyflow.email;

import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.UnknownHostException;
import java.util.concurrent.ThreadLocalRandom;

import org.eclipse.angus.mail.smtp.SMTPAddressFailedException;
import org.eclipse.angus.mail.smtp.SMTPSendFailedException;
import org.eclipse.angus.mail.util.MailConnectException;
import org.springframework.mail.MailSendException;

record DeliveryPolicy(String state, String error, Integer delaySeconds) {
    static DeliveryPolicy accepted() {
        return new DeliveryPolicy("SMTP_ACCEPTED", null, null);
    }

    static DeliveryPolicy classify(Throwable failure, int attempt) {
        // A single message has a single recipient. Spring may wrap its SMTP exception
        // in the failed-messages map rather than the main cause chain.
        if (failure instanceof MailSendException send && !send.getFailedMessages().isEmpty()) {
            failure = send.getFailedMessages().values().iterator().next();
        }
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            int code = switch (cause) {
                case SMTPAddressFailedException e -> e.getReturnCode();
                case SMTPSendFailedException e -> e.getReturnCode();
                default -> 0;
            };
            if (code >= 500 && code < 600) return new DeliveryPolicy("FAILED", "SMTP_" + code, null);
            if (code >= 400 && code < 500) return temporary("SMTP_" + code, attempt);
            // Angus wraps socket failures during connection setup, before any SMTP DATA.
            if (cause instanceof MailConnectException || cause instanceof ConnectException
                    || cause instanceof NoRouteToHostException || cause instanceof UnknownHostException) {
                return temporary("CONNECTION_FAILED", attempt);
            }
        }

        // A read timeout may occur after the server accepted DATA. Do not send again blindly.
        return new DeliveryPolicy("UNKNOWN", "UNCERTAIN_SEND", null);
    }

    private static DeliveryPolicy temporary(String reason, int attempt) {
        if (attempt >= 4) return new DeliveryPolicy("FAILED", reason, null);
        int seconds = switch (attempt) {
            case 1 -> 10;
            case 2 -> 60;
            default -> 300;
        };
        return new DeliveryPolicy("RETRY_WAIT", reason, seconds + ThreadLocalRandom.current().nextInt(3));
    }
}