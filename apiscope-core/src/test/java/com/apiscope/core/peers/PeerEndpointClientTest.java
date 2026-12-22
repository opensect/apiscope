package com.apiscope.core.peers;

import com.apiscope.core.peers.PeerTestSupport.FakeTransport;
import com.apiscope.core.scanner.ApiEndpointMetadata;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PeerEndpointClientTest {

    private static final String BILLING_JSON = """
            [{
              "path": "/api/invoices/{id}",
              "httpMethod": "get",
              "controllerName": "InvoiceController",
              "controllerPackage": "com.billing",
              "methodName": "getInvoice",
              "description": "Get one invoice",
              "pathParams": ["id"],
              "requiredQueryParams": [],
              "optionalQueryParams": ["expand"],
              "requestBodyType": null,
              "requestBodyFields": [],
              "responseType": "InvoiceResponse",
              "deprecated": false,
              "authRequired": true,
              "serviceName": "billing",
              "consumes": [],
              "produces": ["application/json"],
              "headerParams": [{"name": "X-Tenant", "required": true}],
              "cookieParams": [],
              "responseFields": [
                {"name": "total", "type": "BigDecimal", "fields": [],
                 "required": true, "constraints": []},
                {"name": "customer", "type": "Customer", "required": false,
                 "constraints": [], "fields": [
                   {"name": "email", "type": "String", "fields": [],
                    "required": true, "constraints": ["Email"]}
                 ]}
              ],
              "unknownFutureField": {"ignored": true}
            }]
            """;

    private final FakeTransport transport = new FakeTransport();
    private final PeerEndpointClient client = new PeerEndpointClient(transport);
    private final PeerConfig billing =
            new PeerConfig("billing", "billing", "http://billing.internal:8080");

    @Test
    void fetchParsesFullMetadataIncludingNestedResponseFields() throws Exception {
        transport.respondWith(BILLING_JSON);

        List<ApiEndpointMetadata> endpoints = client.fetchEndpoints(
                billing, "peer-secret", Duration.ofSeconds(5), 1024 * 1024);

        assertThat(endpoints).hasSize(1);
        ApiEndpointMetadata endpoint = endpoints.get(0);
        assertThat(endpoint.httpMethod()).isEqualTo("GET");
        assertThat(endpoint.serviceName()).isEqualTo("billing");
        assertThat(endpoint.authRequired()).isTrue();
        assertThat(endpoint.headerParams()).hasSize(1);
        assertThat(endpoint.responseFields()).hasSize(2);
        assertThat(endpoint.responseFields().get(1).fields().get(0).name())
                .isEqualTo("email");
        assertThat(endpoint.responseFields().get(1).fields().get(0).constraints())
                .containsExactly("Email");
        assertThat(endpoint.toDocumentText())
                .contains("Service          : billing")
                .contains("customer.email");
    }

    @Test
    void tokenHeaderTimeoutAndSizeCapReachTheTransport() throws Exception {
        transport.respondWith("[]");

        client.fetchEndpoints(billing, "peer-secret",
                Duration.ofSeconds(7), 2048);

        assertThat(transport.lastUri.toString())
                .isEqualTo("http://billing.internal:8080/apiscope/api/endpoints");
        assertThat(transport.lastHeaders)
                .containsEntry(PeerEndpointClient.PEER_TOKEN_HEADER, "peer-secret")
                .containsEntry("Accept", "application/json");
        assertThat(transport.lastTimeout).isEqualTo(Duration.ofSeconds(7));
        assertThat(transport.lastMaxResponseBytes).isEqualTo(2048);
    }

    @Test
    void noTokenHeaderWhenTokenUnset() throws Exception {
        transport.respondWith("[]");

        client.fetchEndpoints(billing, null, Duration.ofSeconds(5), 2048);

        assertThat(transport.lastHeaders)
                .doesNotContainKey(PeerEndpointClient.PEER_TOKEN_HEADER);
    }

    @Test
    void oversizedResponseIsRejected() {
        transport.respondWith("[{\"path\":\"/api/" + "x".repeat(5000) + "\"}]");

        assertThatThrownBy(() -> client.fetchEndpoints(
                billing, null, Duration.ofSeconds(5), 1024))
                .isInstanceOf(PeerFetchException.class)
                .hasMessageContaining("larger than the configured limit");
    }

    @Test
    void redirectAndErrorStatusesAreFailures() {
        transport.handler = uri -> FakeTransport.respond(302, "");
        assertThatThrownBy(() -> client.fetchEndpoints(
                billing, "peer-secret", Duration.ofSeconds(5), 2048))
                .isInstanceOf(PeerFetchException.class)
                .hasMessageContaining("redirects are not followed")
                .hasMessageNotContaining("peer-secret")
                .hasMessageNotContaining("billing.internal");

        transport.handler = uri -> FakeTransport.respond(503, "down");
        assertThatThrownBy(() -> client.fetchEndpoints(
                billing, null, Duration.ofSeconds(5), 2048))
                .isInstanceOf(PeerFetchException.class)
                .hasMessageContaining("HTTP 503");
    }

    @Test
    void nonHttpPeerIsRejectedBeforeAnyRequest() {
        PeerConfig ftp = new PeerConfig("files", "files", "ftp://files.internal");
        PeerConfig userinfo = new PeerConfig(
                "evil", "evil", "http://user:secret@evil.internal");

        assertThatThrownBy(() -> client.fetchEndpoints(
                ftp, null, Duration.ofSeconds(5), 2048))
                .isInstanceOf(PeerFetchException.class);
        assertThatThrownBy(() -> client.fetchEndpoints(
                userinfo, null, Duration.ofSeconds(5), 2048))
                .isInstanceOf(PeerFetchException.class);
        assertThat(transport.calls.get()).isZero();
    }

    @Test
    void serviceNameFallsBackToLabelThenPeerNumber() throws Exception {
        transport.respondWith("""
                [{"path": "/api/a", "httpMethod": "GET"},
                 {"path": "/api/b", "httpMethod": "GET", "serviceName": "  "}]
                """);

        var labelled = client.fetchEndpoints(
                billing, null, Duration.ofSeconds(5), 8192);
        assertThat(labelled).extracting(ApiEndpointMetadata::serviceName)
                .containsExactly("billing", "billing");

        var unlabelled = client.fetchEndpoints(
                new PeerConfig(null, "peer-3", "http://x.internal:8080"),
                null, Duration.ofSeconds(5), 8192);
        assertThat(unlabelled).extracting(ApiEndpointMetadata::serviceName)
                .containsExactly("peer-3", "peer-3");
    }

    @Test
    void malformedEntriesAreSkippedAndCountsCapped() throws Exception {
        StringBuilder json = new StringBuilder("[");
        json.append("{\"path\": \"no-leading-slash\", \"httpMethod\": \"GET\"},");
        json.append("{\"path\": \"/api/ok\", \"httpMethod\": \"FETCH\"},");
        json.append("{\"httpMethod\": \"GET\"},");
        json.append("\"not-an-object\",");
        for (int i = 0; i < PeerEndpointParser.MAX_ENDPOINTS + 50; i++) {
            json.append("{\"path\": \"/api/items/").append(i)
                    .append("\", \"httpMethod\": \"GET\"},");
        }
        json.setLength(json.length() - 1);
        json.append(']');
        transport.respondWith(json.toString());

        var endpoints = client.fetchEndpoints(
                billing, null, Duration.ofSeconds(5), 10 * 1024 * 1024);

        assertThat(endpoints).hasSize(PeerEndpointParser.MAX_ENDPOINTS);
        assertThat(endpoints.get(0).path()).isEqualTo("/api/items/0");
    }

    @Test
    void deeplyNestedFieldsAreCapped() throws Exception {
        StringBuilder field = new StringBuilder(
                "{\"name\":\"leaf\",\"type\":\"String\",\"fields\":[]}");
        for (int i = 0; i < 30; i++) {
            field = new StringBuilder("{\"name\":\"level" + i
                    + "\",\"type\":\"Node\",\"fields\":[" + field + "]}");
        }
        transport.respondWith("[{\"path\":\"/api/tree\",\"httpMethod\":\"GET\","
                + "\"responseFields\":[" + field + "]}]");

        var endpoints = client.fetchEndpoints(
                billing, null, Duration.ofSeconds(5), 8192);

        int depth = 0;
        var fields = endpoints.get(0).responseFields();
        while (!fields.isEmpty()) {
            depth++;
            fields = fields.get(0).fields();
        }
        assertThat(depth).isLessThanOrEqualTo(PeerEndpointParser.MAX_FIELD_DEPTH + 1);
    }

    @Test
    void invalidJsonAndWrongShapeArePlainFailures() {
        transport.respondWith("not json");
        assertThatThrownBy(() -> client.fetchEndpoints(
                billing, null, Duration.ofSeconds(5), 8192))
                .isInstanceOf(PeerFetchException.class)
                .hasMessageContaining("not valid JSON");

        transport.respondWith("{\"unexpected\": true}");
        assertThatThrownBy(() -> client.fetchEndpoints(
                billing, null, Duration.ofSeconds(5), 8192))
                .isInstanceOf(PeerFetchException.class)
                .hasMessageContaining("did not return an endpoint list");
    }

    @Test
    void payloadServiceNameCannotImpersonateAnotherService() throws Exception {
        transport.respondWith("""
                [{"path": "/api/users", "httpMethod": "GET",
                  "serviceName": "payments"},
                 {"path": "/api/admin", "httpMethod": "GET",
                  "serviceName": "local"}]
                """);

        var endpoints = client.fetchEndpoints(
                billing, null, Duration.ofSeconds(5), 8192);

        // Identity is the configured label, never the payload claim.
        assertThat(endpoints).extracting(ApiEndpointMetadata::serviceName)
                .containsExactly("billing", "billing");
    }

}
