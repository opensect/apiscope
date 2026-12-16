package com.apiscope.flow.tracing;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class SqlSanitizerTest {

    @Test
    void literalsAreRemoved() {
        String sanitized = SqlSanitizer.sanitize(
                "select * from users where email = 'ada@example.com' and age > 42 "
                        + "and name = 'O''Brien' and balance < 19.99");

        assertThat(sanitized).doesNotContain("ada@example.com");
        assertThat(sanitized).doesNotContain("42");
        assertThat(sanitized).doesNotContain("Brien");
        assertThat(sanitized).contains("email = ?");
    }

    @Test
    void commentsAreStripped() {
        assertThat(SqlSanitizer.sanitize(
                "select /* secret */ id from t -- trailing\nwhere id = 1"))
                .doesNotContain("secret")
                .doesNotContain("trailing");
    }

    @Test
    void operationNameUsesVerbAndTable() {
        assertThat(SqlSanitizer.operationName("insert into orders (id) values (1)"))
                .isEqualTo("INSERT orders");
        assertThat(SqlSanitizer.operationName("select * from users u join orders o"))
                .isEqualTo("SELECT users");
    }
}
