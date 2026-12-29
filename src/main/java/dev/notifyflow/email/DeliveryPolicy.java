package dev.notifyflow.email;

import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.UnknownHostException;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;

import org.eclipse.angus.mail.smtp.SMTPAddressFailedException;
import org.eclipse.angus.mail.smtp.SMTPSendFailedException;
import org.eclipse.angus.mail.util.MailConnectException;
import org.springframework.mail.MailSendException;

import jakarta.mail.MessagingException;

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
        var pending = new ArrayDeque<Throwable>();
        Set<Throwable> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        pending.add(failure);
        while (!pending.isEmpty()) {
            Throwable cause = pending.removeFirst();
            if (!visited.add(cause)) continue;
            int code = switch (cause) {
                case SMTPAddressFailedException e -> e.getReturnCode();
                case SMTPSendFailedException e -> e.getReturnCode();
                default -> 0;
            };
            if (code >= 500 && code < 600) return new DeliveryPolicy("FAILED", "SMTP_" + code, null);
            if (code >= 400 && code < 500) return temporary("SMTP_" + code, attempt);
            // A failed connection attempt happens before SMTP DATA can be accepted.
            if (cause instanceof MailConnectException || cause instanceof ConnectException
                    || cause instanceof NoRouteToHostException || cause instanceof UnknownHostException) {
                return temporary("CONNECTION_FAILED", attempt);
            }
            if (cause.getCause() != null) pending.addLast(cause.getCause());
            if (cause instanceof MessagingException messaging && messaging.getNextException() != null) {
                pending.addLast(messaging.getNextException());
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