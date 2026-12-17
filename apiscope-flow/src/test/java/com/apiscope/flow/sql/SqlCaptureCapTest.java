package com.apiscope.flow.sql;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class SqlCaptureCapTest {

    @Test
    void statementCountAndLengthCapped() {
        SqlCapture.begin();
        for (int i = 0; i < SqlCapture.MAX_STATEMENTS + 50; i++) {
            SqlCapture.add("select " + i);
        }
        SqlCapture.add("x".repeat(10_000));
        List<String> drained = SqlCapture.drain();
        assertThat(drained).hasSize(SqlCapture.MAX_STATEMENTS + 1);
        assertThat(drained.get(drained.size() - 1))
                .contains("omitted");
    }

    @Test
    void longStatementTruncated() {
        SqlCapture.begin();
        SqlCapture.add("x".repeat(10_000));
        List<String> drained = SqlCapture.drain();
        assertThat(drained).hasSize(1);
        assertThat(drained.get(0)).hasSize(SqlCapture.MAX_STATEMENT_CHARS);
    }
}
