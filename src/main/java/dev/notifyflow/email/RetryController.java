package dev.notifyflow.email;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.security.Principal;
import java.util.UUID;

import static org.springframework.http.HttpStatus.*;

@RestController
class RetryController {
    private final MailQueue queue;

    RetryController(MailQueue queue) {
        this.queue = queue;
    }

    record Request(@NotBlank @Size(max = 240) String reason) {}

    @PostMapping("/v1/admin/email/{id}/retry")
    @ResponseStatus(ACCEPTED)
    void retry(@PathVariable UUID id, @Valid @RequestBody Request request, Principal operator) {
        if (!queue.retry(id, operator.getName(), request.reason().strip())) {
            throw new ResponseStatusException(CONFLICT, "Only failed jobs may be requeued");
        }
    }
}
