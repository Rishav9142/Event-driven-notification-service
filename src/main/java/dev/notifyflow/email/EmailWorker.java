package dev.notifyflow.email;

import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
class EmailWorker {
    private static final Logger log = LoggerFactory.getLogger(EmailWorker.class);
    private final MailQueue queue;
    private final JavaMailSender mail;
    private final MeterRegistry metrics;

    EmailWorker(MailQueue queue, JavaMailSender mail, MeterRegistry metrics) {
        this.queue = queue;
        this.mail = mail;
        this.metrics = metrics;
    }

    @Scheduled(fixedDelay = 300)
    void deliver() {
        for (int i = 0; i < 25; i++) {
            var job = queue.claim();
            if (job.isEmpty()) return;
            send(job.get());
        }
    }

    @Scheduled(fixedDelay = 15000)
    void sweep() {
        queue.expireLeases();
    }

    private void send(MailQueue.Job job) {
        DeliveryPolicy result;
        try {
            mail.send(message -> {
                message.setFrom("notifyflow@example.test");
                message.setRecipients(jakarta.mail.Message.RecipientType.TO, job.address());
                message.setHeader("X-NotifyFlow-Event", job.eventId().toString());
                var type = dev.notifyflow.intake.NotificationType.valueOf(job.type());
                message.setSubject(type.subject(job.taskId()), "UTF-8");
                message.setText(type.body(job.taskId(), job.title()), "UTF-8");
            });
            result = DeliveryPolicy.accepted();
        } catch (RuntimeException failure) {
            result = DeliveryPolicy.classify(failure, job.attempt());
        }
        if (queue.finish(job, result)) {
            metrics.counter("notifyflow.email.attempts", "outcome", result.state()).increment();
            log.info("eventId={} channel=email attempt={} outcome={}", job.eventId(), job.attempt(), result.state());
        } else {
            log.warn("Stale email claim eventId={}", job.eventId());
        }
    }
}
