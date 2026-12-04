package com.settlementdesk.telemetry;

import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.api.trace.propagation.W3CTraceContextPropagator;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.propagation.TextMapGetter;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Component
public class WorkTracing {
    private static final String TRACEPARENT = "traceparent";
    private static final W3CTraceContextPropagator PROPAGATOR = W3CTraceContextPropagator.getInstance();
    private static final TextMapGetter<Map<String, String>> GETTER = new TextMapGetter<>() {
        @Override
        public Iterable<String> keys(Map<String, String> carrier) {
            return carrier == null ? List.of() : carrier.keySet();
        }

        @Override
        public String get(Map<String, String> carrier, String key) {
            return carrier == null ? null : carrier.get(key);
        }
    };
    private final Tracer tracer;

    public WorkTracing(ObjectProvider<OpenTelemetry> telemetry) {
        tracer = telemetry.getIfAvailable(OpenTelemetry::noop).getTracer("settlement-desk.bank-work");
    }

    public static String currentTraceparent() {
        var context = Span.current().getSpanContext();
        if (!context.isValid() || !context.isSampled()) return null;
        var carrier = new HashMap<String, String>();
        PROPAGATOR.inject(Context.current(), carrier, Map::put);
        return carrier.get(TRACEPARENT);
    }

    public Span start(UUID workId, String kind, String traceparent, long queueMillis) {
        if (traceparent == null) return Span.getInvalid();
        var context = PROPAGATOR.extract(Context.root(), Map.of(TRACEPARENT, traceparent), GETTER);
        if (!Span.fromContext(context).getSpanContext().isValid()) return Span.getInvalid();
        return tracer.spanBuilder("settlement.bank.work").setParent(context)
            .setAttribute("settlement.work.id", workId.toString())
            .setAttribute("settlement.work.kind", kind)
            .setAttribute("settlement.work.queue_ms", Math.max(0L, queueMillis))
            .startSpan();
    }
}
