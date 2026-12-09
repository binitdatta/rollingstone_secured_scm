package com.rollingstone.audit;

import java.lang.reflect.Method;

import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.reflect.MethodSignature;
import org.springframework.context.expression.MethodBasedEvaluationContext;
import org.springframework.core.DefaultParameterNameDiscoverer;
import org.springframework.core.annotation.Order;
import org.springframework.expression.spel.standard.SpelExpressionParser;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.rollingstone.audit.AuditEvent.AuditOutcome;
import com.rollingstone.audit.AuditEvent.AuthorizationDecision;

/**
 * Records {@link Audited} operations. The operation and its SUCCESS event run in one transaction (joining an outer
 * one if present). On failure, a FAILURE event is written in a separate transaction, then the exception propagates.
 *
 * <p>Implements: FEDRAMP §10 "Coverage"; docs/plan/PHASE-2-FOUNDATION.md §2.4 "Transport".
 */
@Aspect
@Order(0)
public class AuditedAspect {

    private static final SpelExpressionParser PARSER = new SpelExpressionParser();
    private static final DefaultParameterNameDiscoverer NAMES = new DefaultParameterNameDiscoverer();

    private final AuditRecorder recorder;
    private final AuditEventFactory events;
    private final TransactionTemplate transaction;

    public AuditedAspect(AuditRecorder recorder, AuditEventFactory events, PlatformTransactionManager transactionManager) {
        this.recorder = recorder;
        this.events = events;
        this.transaction = new TransactionTemplate(transactionManager);
    }

    @Around("@annotation(audited)")
    public Object audit(ProceedingJoinPoint joinPoint, Audited audited) throws Throwable {
        Method method = ((MethodSignature) joinPoint.getSignature()).getMethod();
        try {
            return transaction.execute(status -> {
                Object result = proceed(joinPoint);
                recorder.recordInCurrentTransaction(events.forCurrentCaller(AuditEvent.DOMAIN_ACTION, audited.action(),
                        resource(audited, method, joinPoint.getArgs(), result), AuthorizationDecision.ALLOW,
                        AuditOutcome.SUCCESS, null));
                return result;
            });
        }
        catch (Throwable failure) {
            Throwable cause = failure instanceof ProceedFailure wrapper ? wrapper.getCause() : failure;
            recorder.recordIndependently(events.forCurrentCaller(AuditEvent.DOMAIN_ACTION, audited.action(),
                    resource(audited, method, joinPoint.getArgs(), null), AuthorizationDecision.ALLOW, AuditOutcome.FAILURE,
                    cause.getClass().getSimpleName()));
            throw cause;
        }
    }

    private static Object proceed(ProceedingJoinPoint joinPoint) {
        try {
            return joinPoint.proceed();
        }
        catch (RuntimeException | Error ex) {
            throw ex;
        }
        catch (Throwable checked) {
            throw new ProceedFailure(checked);
        }
    }

    static String resource(Audited audited, Method method, Object[] args, Object result) {
        if (audited.resourceId().isBlank()) {
            return audited.resource();
        }
        try {
            MethodBasedEvaluationContext context = new MethodBasedEvaluationContext(null, method, args, NAMES);
            context.setVariable("result", result);
            Object id = PARSER.parseExpression(audited.resourceId()).getValue(context);
            return id == null ? audited.resource() : audited.resource() + "/" + id;
        }
        catch (RuntimeException ex) {
            return audited.resource();
        }
    }

    private static final class ProceedFailure extends RuntimeException {

        ProceedFailure(Throwable cause) {
            super(cause);
        }
    }
}
