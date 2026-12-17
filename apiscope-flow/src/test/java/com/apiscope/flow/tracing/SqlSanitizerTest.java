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
    void combinedLiteralAndCommentCasesDoNotLeak() {
        // Comment markers inside literals, quotes inside comments,
        // dollar-quoted / backslash / hex / unterminated literals.
        assertThat(SqlSanitizer.sanitize(
                "select * from t where note = 'a -- secret' and x = 1"))
                .doesNotContain("secret").contains("note = ?");
        assertThat(SqlSanitizer.sanitize(
                "select * from t where note = 'a /* secret */ b'"))
                .doesNotContain("secret");
        assertThat(SqlSanitizer.sanitize(
                "select /* it's a comment */ id from t where x = 'y'"))
                .doesNotContain("comment").doesNotContain("'y'");
        assertThat(SqlSanitizer.sanitize(
                "select * from t where body = $$secret -- text$$ and id = 2"))
                .doesNotContain("secret");
        assertThat(SqlSanitizer.sanitize(
                "select * from t where body = $tag$secret$tag$"))
                .doesNotContain("secret");
        assertThat(SqlSanitizer.sanitize(
                "select * from t where name = 'it\\'s secret' and id = 3"))
                .doesNotContain("secret");
        assertThat(SqlSanitizer.sanitize(
                "select * from t where hash = X'DEADBEEF' and n = 0xCAFE"))
                .doesNotContain("DEADBEEF").doesNotContain("CAFE");
        assertThat(SqlSanitizer.sanitize(
                "select * from t where name = 'unterminated secret"))
                .doesNotContain("secret");
        assertThat(SqlSanitizer.sanitize(
                "select * from t where x = E'escaped\\' secret'"))
                .doesNotContain("secret");
    }

    @Test
    void operationNameUsesVerbAndTable() {
        assertThat(SqlSanitizer.operationName("insert into orders (id) values (1)"))
                .isEqualTo("INSERT orders");
        assertThat(SqlSanitizer.operationName("select * from users u join orders o"))
                .isEqualTo("SELECT users");
    }
}
