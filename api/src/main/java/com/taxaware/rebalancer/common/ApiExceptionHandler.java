package com.taxaware.rebalancer.common;

import com.taxaware.rebalancer.quant.QuantEngineException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.client.ResourceAccessException;

/** Turns domain exceptions into RFC 9457 problem responses, so clients get one consistent error shape. */
@RestControllerAdvice
public class ApiExceptionHandler {

    @ExceptionHandler(NotFoundException.class)
    ProblemDetail notFound(NotFoundException e) {
        return problem(HttpStatus.NOT_FOUND, "Not found", e.getMessage());
    }

    @ExceptionHandler(BusinessRuleException.class)
    ProblemDetail businessRule(BusinessRuleException e) {
        return problem(HttpStatus.UNPROCESSABLE_ENTITY, "Business rule violated", e.getMessage());
    }

    @ExceptionHandler(ConflictException.class)
    ProblemDetail conflict(ConflictException e) {
        return problem(HttpStatus.CONFLICT, "Conflict", e.getMessage());
    }

    @ExceptionHandler(com.taxaware.rebalancer.security.ForbiddenException.class)
    ProblemDetail forbidden(RuntimeException e) {
        return problem(HttpStatus.FORBIDDEN, "Forbidden", e.getMessage());
    }

    /** @PreAuthorize refusals. */
    @ExceptionHandler(org.springframework.security.authorization.AuthorizationDeniedException.class)
    ProblemDetail denied(RuntimeException e) {
        return problem(HttpStatus.FORBIDDEN, "Forbidden", "Your role does not allow this");
    }

    @ExceptionHandler(com.taxaware.rebalancer.security.TokenService.InvalidTokenException.class)
    ProblemDetail invalidToken(RuntimeException e) {
        return problem(HttpStatus.UNAUTHORIZED, "Invalid token", e.getMessage());
    }

    /** The database's own guard (e.g. the four-eyes CHECK) caught something the service let through. */
    @ExceptionHandler(org.springframework.dao.DataIntegrityViolationException.class)
    ProblemDetail integrity(RuntimeException e) {
        return problem(HttpStatus.CONFLICT, "Rejected by the database", "The change breaks a data rule and was not saved");
    }

    @ExceptionHandler(com.taxaware.rebalancer.signing.RecordIntegrityException.class)
    ProblemDetail recordIntegrity(com.taxaware.rebalancer.signing.RecordIntegrityException e) {
        return problem(HttpStatus.CONFLICT, "Record failed its integrity check", e.getMessage());
    }

    @ExceptionHandler(ServiceUnavailableException.class)
    ProblemDetail unavailable(ServiceUnavailableException e) {
        return problem(HttpStatus.SERVICE_UNAVAILABLE, "Service unavailable", e.getMessage());
    }

    @ExceptionHandler(QuantEngineException.class)
    ProblemDetail quantEngine(QuantEngineException e) {
        return problem(HttpStatus.BAD_GATEWAY, "Quant engine error", e.getMessage());
    }

    @ExceptionHandler(ResourceAccessException.class)
    ProblemDetail quantUnreachable(ResourceAccessException e) {
        return problem(HttpStatus.BAD_GATEWAY, "Quant engine unreachable", e.getMessage());
    }

    /** A concurrent update won the race on a @Version row; the caller should reload and retry. */
    @ExceptionHandler(org.springframework.orm.ObjectOptimisticLockingFailureException.class)
    ProblemDetail optimisticLock(RuntimeException e) {
        return problem(HttpStatus.CONFLICT, "Conflict", "The data changed while you were working on it; reload and try again");
    }

    /** Waited longer than lock_timeout for a row another request holds (e.g. a long approval). */
    @ExceptionHandler(org.springframework.dao.PessimisticLockingFailureException.class)
    ProblemDetail lockTimeout(RuntimeException e) {
        return problem(HttpStatus.CONFLICT, "Busy", "This portfolio is being changed by another request; try again in a moment");
    }

    private static ProblemDetail problem(HttpStatus status, String title, String detail) {
        ProblemDetail pd = ProblemDetail.forStatusAndDetail(status, detail);
        pd.setTitle(title);
        return pd;
    }
}
