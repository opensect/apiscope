package com.apiscope.flow.tracing;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tracing edge cases: traceparent strictness variants, sampling extremes,
 * and SQL sanitizer literal handling.
 */
class TracingEdgeCasesTest {

    private static final String TRACE_ID = "4bf92f3577b34da6a3ce929d0e0e4736";
    private static final String SPAN_ID = "00f067aa0ba902b7";

    @Test
    @DisplayName("traceparent: uppercase hex is normalised, flags bit 0 decides sampling")
    void traceparent_normalisationAndFlags() {
        var parsed = TraceParent.parse(
                "00-" + TRACE_ID.toUpperCase() + "-" + SPAN_ID.toUpperCase() + "-03");
        assertThat(parsed).isPresent();
        assertThat(parsed.get().traceId()).isEqualTo(TRACE_ID);
        assertThat(parsed.get().sampled()).isTrue();

        assertThat(TraceParent.parse("00-" + TRACE_ID + "-" + SPAN_ID + "-02")
                .orElseThrow().sampled()).isFalse();
        assertThat(TraceParent.parse("  00-" + TRACE_ID + "-" + SPAN_ID + "-01  "))
                .isPresent();
    }

    @Test
    @DisplayName("traceparent: ff version, zero ids, wrong lengths, extra parts rejected")
    void traceparent_strictness() {
        assertThat(TraceParent.parse("ff-" + TRACE_ID + "-" + SPAN_ID + "-01")).isEmpty();
        assertThat(TraceParent.parse("00-" + "0".repeat(32) + "-" + SPAN_ID + "-01"))
                .isEmpty();
        assertThat(TraceParent.parse("00-" + TRACE_ID + "-" + "0".repeat(16) + "-01"))
                .isEmpty();
        assertThat(TraceParent.parse("00-" + TRACE_ID.substring(1) + "-" + SPAN_ID + "-01"))
                .isEmpty();
        assertThat(TraceParent.parse("00-" + TRACE_ID + "-" + SPAN_ID + "-01-extra"))
                .isEmpty();
        assertThat(TraceParent.parse("00-" + TRACE_ID + "-" + SPAN_ID + "-zz")).isEmpty();
        assertThat(TraceParent.parse(null)).isEmpty();
    }

    @Test
    @DisplayName("trace id validation is lowercase-only by contract (UI search)")
    void traceIdValidation_lowercaseOnly() {
        assertThat(TraceParent.isValidTraceId(TRACE_ID)).isTrue();
        assertThat(TraceParent.isValidTraceId(TRACE_ID.toUpperCase())).isFalse();
        assertThat(TraceParent.isValidTraceId("0".repeat(32))).isFalse();
        assertThat(TraceParent.isValidSpanId(SPAN_ID)).isTrue();
        assertThat(TraceParent.isValidSpanId(TRACE_ID)).isFalse();
    }

    @Test
    @DisplayName("sampling ratio 1.0 samples everything, 0.0 nothing, deterministically")
    void samplingExtremes() {
        TracingService all = new TracingService(
                new TracingProperties(true, null, List.of(), null, 1.0, 1000, 2),
                new SpanStore(1000), null);
        TracingService none = new TracingService(
                new TracingProperties(true, null, List.of(), null, 0.0, 1000, 2),
                new SpanStore(1000), null);

        for (int i = 0; i < 20; i++) {
            String traceId = TraceParent.newTraceId();
            assertThat(all.isSampled(traceId)).isTrue();
            assertThat(none.isSampled(traceId)).isFalse();
        }
    }

    @Test
    @DisplayName("SQL sanitizer removes IN-list, decimal, and escaped-quote literals")
    void sqlSanitizer_literals() {
        assertThat(SqlSanitizer.sanitize(
                "select * from users where id in (1, 2, 3) and name = 'O''Brien'"))
                .isEqualTo("select * from users where id in (?, ?, ?) and name = ?");
        assertThat(SqlSanitizer.sanitize(
                "update accounts set balance = balance - 19.99 where id = 42"))
                .isEqualTo("update accounts set balance = balance - ? where id = ?");
        assertThat(SqlSanitizer.sanitize(null)).isEmpty();
    }

    @Test
    @DisplayName("SQL sanitizer keeps identifier digits and caps length at 500")
    void sqlSanitizer_identifiersAndCap() {
        assertThat(SqlSanitizer.sanitize("select t2.col1 from table2 t2"))
                .isEqualTo("select t2.col1 from table2 t2");
        String longSql = "select " + "x, ".repeat(300) + "y from t";
        assertThat(SqlSanitizer.sanitize(longSql)).hasSize(500);
    }

    @Test
    @DisplayName("operation name uses verb + first table, falls back gracefully")
    void operationName_variants() {
        assertThat(SqlSanitizer.operationName(
                "insert into orders (id) values (1)")).isEqualTo("INSERT orders");
        assertThat(SqlSanitizer.operationName(
                "select * from users u join orders o on o.user_id = u.id"))
                .isEqualTo("SELECT users");
        assertThat(SqlSanitizer.operationName("vacuum")).isEqualTo("VACUUM");
        assertThat(SqlSanitizer.operationName("  ")).isEqualTo("db query");
        assertThat(SqlSanitizer.operationName(null)).isEqualTo("db query");
    }
}
